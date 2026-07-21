import json
import tempfile
import unittest
import wave
from pathlib import Path

from movsub_gen.asr import AudioRegion, SenseVoiceRecognizer, infer_text_language, plan_regions_from_activity
from movsub_gen.media import MediaTools, parse_ffmpeg_progress
from movsub_gen.models import SubtitleCue
from movsub_gen.processes import ProcessResult
from movsub_gen.progress import CancellationToken, GlobalRuntimeError, OperationCancelled
from movsub_gen.translation import (
    LlamaCliTranslator,
    TranslationProtocolError,
    build_llama_command,
    build_translation_prompt,
    parse_numbered_translations,
)


class MediaToolsTests(unittest.TestCase):
    def test_extract_audio_invokes_ffmpeg_with_required_pcm_format(self):
        calls = []
        progress = []

        class ProcessRunner:
            def run(self, command, **kwargs):
                calls.append(command)
                kwargs["on_stdout_line"]("out_time_us=1250000")
                return ProcessResult(0, "", "")

        tools = MediaTools(ffmpeg="ffmpeg-custom", process_runner=ProcessRunner())
        tools.extract_audio(
            Path("movie.mkv"),
            Path("audio.wav"),
            duration_ms=2000,
            on_progress=lambda current, total: progress.append((current, total)),
            token=CancellationToken(),
        )
        self.assertEqual(calls[0][0], "ffmpeg-custom")
        self.assertIn("pcm_s16le", calls[0])
        self.assertEqual(calls[0][-1], "audio.wav")
        self.assertEqual(progress, [(1250, 2000), (2000, 2000)])

    def test_ffmpeg_progress_uses_processed_media_milliseconds(self):
        self.assertEqual(parse_ffmpeg_progress("out_time_us=1250000"), 1250)
        self.assertIsNone(parse_ffmpeg_progress("progress=continue"))

    def test_read_wave_rejects_wrong_sample_rate(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            path = Path(temp_dir) / "bad.wav"
            with wave.open(str(path), "wb") as output:
                output.setnchannels(1)
                output.setsampwidth(2)
                output.setframerate(8000)
                output.writeframes(b"\0\0" * 80)
            with self.assertRaisesRegex(ValueError, "16000"):
                MediaTools.read_pcm16_wave(path)

    def test_probe_parses_ffprobe_json(self):
        def runner(command, **kwargs):
            payload = '{"format":{"duration":"12.5"},"streams":[{"codec_type":"audio","codec_name":"aac"}]}'
            return type("Result", (), {"returncode": 0, "stdout": payload, "stderr": ""})()

        info = MediaTools(ffmpeg="ffmpeg", ffprobe="ffprobe", runner=runner).probe(Path("movie.mp4"))
        self.assertEqual(info["duration_seconds"], 12.5)
        self.assertEqual(info["audio_streams"][0]["codec_name"], "aac")


class RegionPlanningTests(unittest.TestCase):
    def test_groups_activity_and_splits_at_max_window(self):
        activity = [False] * 3 + [True] * 14 + [False] * 4
        regions = plan_regions_from_activity(
            activity,
            frame_ms=500,
            min_speech_ms=500,
            max_window_ms=5000,
            padding_ms=0,
        )
        self.assertEqual(regions, [AudioRegion(1500, 6500), AudioRegion(6500, 8500)])

    def test_short_silence_inside_speech_is_bridged(self):
        activity = [False, True, True, False, True, True, False]
        regions = plan_regions_from_activity(
            activity,
            frame_ms=200,
            min_speech_ms=400,
            max_window_ms=5000,
            padding_ms=0,
            bridge_silence_ms=300,
        )
        self.assertEqual(regions, [AudioRegion(200, 1200)])


class SenseVoiceTests(unittest.TestCase):
    def test_infers_english_and_japanese_from_recognized_text(self):
        self.assertEqual(infer_text_language("The chieftain called for the boy."), "en")
        self.assertEqual(infer_text_language("学校販売のパンを買う。"), "ja")

    def test_configures_official_sense_voice_backend(self):
        captured = {}

        class OfflineRecognizer:
            @staticmethod
            def from_sense_voice(**kwargs):
                captured.update(kwargs)
                return object()

        module = type("Sherpa", (), {"OfflineRecognizer": OfflineRecognizer})
        recognizer = SenseVoiceRecognizer(Path("sensevoice"), "ja", num_threads=3, sherpa_module=module)
        self.assertEqual(captured["model"], str(recognizer.model_dir / "model.int8.onnx"))
        self.assertEqual(captured["tokens"], str(recognizer.model_dir / "tokens.txt"))
        self.assertEqual(captured["language"], "ja")
        self.assertTrue(captured["use_itn"])

    def test_sense_voice_validation_lists_required_files(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            self.assertEqual(
                SenseVoiceRecognizer.validate_model_dir(Path(temp_dir)),
                ["model.int8.onnx", "tokens.txt"],
            )


class TranslationProtocolTests(unittest.TestCase):
    def test_prompt_states_exact_output_key_and_example(self):
        prompt = build_translation_prompt([SubtitleCue(0, 1000, "Hello", language="en")], "en")
        self.assertIn('"translation": "中文翻译"', prompt)
        self.assertIn("Never copy the input key named source", prompt)

    def test_unified_llama_binary_uses_cli_subcommand(self):
        command = build_llama_command(
            Path("llama.exe"), Path("qwen.gguf"), Path("prompt.txt"), context_size=4096, gpu_layers=0
        )
        self.assertEqual(command[:2], ["llama.exe", "cli"])
        self.assertIn("--reasoning", command)
        self.assertEqual(command[command.index("--reasoning") + 1], "off")

    def test_legacy_llama_cli_does_not_use_subcommand(self):
        command = build_llama_command(
            Path("llama-cli.exe"), Path("qwen.gguf"), Path("prompt.txt"), context_size=4096, gpu_layers=99
        )
        self.assertEqual(command[0], "llama-cli.exe")
        self.assertEqual(command[1], "-m")
        self.assertIn("--single-turn", command)
        self.assertIn("--reasoning", command)

    def test_extracts_json_array_from_llama_noise(self):
        raw = 'loader noise\n[{"id":1,"translation":"你好"},{"id":2,"translation":"世界"}]\nperf stats'
        self.assertEqual(parse_numbered_translations(raw, 2), ["你好", "世界"])

    def test_rejects_missing_or_reordered_ids(self):
        raw = json.dumps([{"id": 2, "translation": "世界"}])
        with self.assertRaises(TranslationProtocolError):
            parse_numbered_translations(raw, 2)

    def test_translator_retries_each_cue_after_bad_batch(self):
        responses = iter(
            [
                "not-json",
                '[{"id":1,"translation":"你好"}]',
                '[{"id":1,"translation":"世界"}]',
            ]
        )
        prompts = []

        def invoke(prompt):
            prompts.append(prompt)
            return next(responses)

        translator = LlamaCliTranslator(invoke=invoke, batch_size=2)
        cues = [SubtitleCue(0, 1000, "Hello", language="en"), SubtitleCue(1000, 2000, "World", language="en")]
        translated = translator.translate(cues, "en")
        self.assertEqual([cue.translated_text for cue in translated], ["你好", "世界"])
        self.assertEqual(len(prompts), 3)

    def test_translator_splits_large_bad_batch_before_single_cue_fallback(self):
        responses = iter(
            [
                "not-json",
                '[{"id":1,"translation":"甲"},{"id":2,"translation":"乙"}]',
                '[{"id":1,"translation":"丙"},{"id":2,"translation":"丁"}]',
            ]
        )
        prompts = []

        def invoke(prompt):
            prompts.append(prompt)
            return next(responses)

        translator = LlamaCliTranslator(invoke=invoke, batch_size=4)
        cues = [SubtitleCue(i * 1000, (i + 1) * 1000, str(i), language="ja") for i in range(4)]
        translated = translator.translate(cues, "ja")
        self.assertEqual([cue.translated_text for cue in translated], ["甲", "乙", "丙", "丁"])
        self.assertEqual(len(prompts), 3)


class ProgressAwareBackendTests(unittest.TestCase):
    def test_asr_reports_each_completed_region(self):
        recognizer = object.__new__(SenseVoiceRecognizer)
        recognizer.model_id = "fake"
        recognizer.recognize = lambda samples, sample_rate: ("hello", "en")
        progress = []
        with tempfile.TemporaryDirectory() as temp_dir:
            audio = Path(temp_dir) / "audio.wav"
            with wave.open(str(audio), "wb") as output:
                output.setnchannels(1)
                output.setsampwidth(2)
                output.setframerate(16000)
                output.writeframes(
                    b"\x00\x00" * 16000
                    + b"\x10\x27\xf0\xd8" * 8000
                    + b"\x00\x00" * 16000
                )
            cues = recognizer.transcribe(
                audio,
                "en",
                on_progress=lambda current, total: progress.append((current, total)),
                token=CancellationToken(),
            )
        self.assertTrue(cues)
        self.assertEqual(progress[-1][0], progress[-1][1])

    def test_translation_reports_completed_cues(self):
        translator = LlamaCliTranslator(
            invoke=lambda prompt: '[{"id":1,"translation":"甲"},{"id":2,"translation":"乙"}]',
            batch_size=2,
        )
        cues = [
            SubtitleCue(0, 1000, "a", language="en"),
            SubtitleCue(1000, 2000, "b", language="en"),
        ]
        progress = []
        translator.translate(
            cues,
            "en",
            on_progress=lambda current, total: progress.append((current, total)),
            token=CancellationToken(),
        )
        self.assertEqual(progress, [(2, 2)])

    def test_cancelled_translation_does_not_invoke_model(self):
        invoked = []
        translator = LlamaCliTranslator(invoke=lambda prompt: invoked.append(prompt) or "[]")
        token = CancellationToken()
        token.cancel()
        with self.assertRaises(OperationCancelled):
            translator.translate(
                [SubtitleCue(0, 1000, "a", language="en")],
                "en",
                token=token,
            )
        self.assertEqual(invoked, [])

    def test_cuda_out_of_memory_is_not_downgraded_to_translation_failure(self):
        class ProcessRunner:
            def run(self, command, **kwargs):
                return ProcessResult(1, "", "CUDA out of memory")

        translator = LlamaCliTranslator(
            executable=Path("llama-cli.exe"),
            model=Path("qwen.gguf"),
            process_runner=ProcessRunner(),
        )
        with self.assertRaises(GlobalRuntimeError):
            translator.translate(
                [SubtitleCue(0, 1000, "a", language="en")],
                "en",
                token=CancellationToken(),
            )


if __name__ == "__main__":
    unittest.main()
