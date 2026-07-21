import json
import tempfile
import unittest
from array import array
from pathlib import Path

from movsub_gen.asr import FunAsrNanoRecognizer, detect_speech_regions
from movsub_gen.models import SubtitleCue
from movsub_gen.pipeline import GenerationConfig, GenerationPipeline, ensure_output_space


class EnergyVadTests(unittest.TestCase):
    def test_detects_loud_middle_and_ignores_quiet_edges(self):
        samples = array("h", [0] * 1600 + [5000, -5000] * 1600 + [0] * 1600)
        regions = detect_speech_regions(
            samples,
            sample_rate=16000,
            frame_ms=100,
            min_speech_ms=100,
            max_window_ms=5000,
            padding_ms=0,
        )
        self.assertEqual([(r.start_ms, r.end_ms) for r in regions], [(100, 300)])


class FakeStream:
    def __init__(self):
        self.accepted = None
        self.result = type("Result", (), {"text": " Hello ", "lang": "en"})()

    def accept_waveform(self, sample_rate, samples):
        self.accepted = (sample_rate, samples)


class FakeRecognizer:
    def __init__(self):
        self.stream = FakeStream()
        self.decoded = False

    def create_stream(self):
        return self.stream

    def decode_stream(self, stream):
        self.decoded = True


class FakeOfflineRecognizer:
    kwargs = None
    recognizer = FakeRecognizer()

    @classmethod
    def from_funasr_nano(cls, **kwargs):
        cls.kwargs = kwargs
        return cls.recognizer


class FunAsrTests(unittest.TestCase):
    def test_uses_official_funasr_factory_and_returns_text_language(self):
        module = type("Sherpa", (), {"OfflineRecognizer": FakeOfflineRecognizer})()
        recognizer = FunAsrNanoRecognizer(Path("model"), "auto", sherpa_module=module)
        text, language = recognizer.recognize(array("h", [1000, -1000]), 16000)
        self.assertEqual((text, language), ("Hello", "en"))
        self.assertEqual(FakeOfflineRecognizer.kwargs["language"], "")
        self.assertTrue(FakeOfflineRecognizer.kwargs["encoder_adaptor"].endswith("encoder_adaptor.int8.onnx"))
        self.assertTrue(FakeOfflineRecognizer.recognizer.decoded)


class FakeMedia:
    def probe(self, source):
        return {"duration_seconds": 1.0, "audio_streams": [{"codec_name": "aac"}]}

    def extract_audio(self, source, destination, **kwargs):
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(b"wave")
        kwargs["on_progress"](1000, 1000)


class FakeAsr:
    model_id = "fake-asr-v1"

    def transcribe(self, audio_path, language, **kwargs):
        kwargs["on_progress"](1, 1)
        return [SubtitleCue(0, 1000, "Hello", language="en")]


class FakeTranslator:
    model_id = "fake-qwen-v1"

    def translate(self, cues, source_language, **kwargs):
        kwargs["on_progress"](len(cues), len(cues))
        cue = cues[0]
        return [SubtitleCue(cue.start_ms, cue.end_ms, cue.source_text, "你好", "en")]


class FakeMuxer:
    def __init__(self):
        self.calls = []

    def mux(self, source, ass_path, destination, language, **kwargs):
        self.calls.append((source, ass_path, destination, language))
        kwargs["on_progress"](1000, 1000)
        destination.write_bytes(b"mkv")
        return destination

    def is_valid_embedded_output(self, path, token=None):
        return path.is_file()


class PipelineTests(unittest.TestCase):
    def test_generates_two_subtitles_report_and_skips_completed_video(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            video = root / "movie.mkv"
            video.write_bytes(b"video")
            pipeline = GenerationPipeline(FakeMedia(), FakeAsr(), FakeTranslator())
            config = GenerationConfig(language="auto", force=False, cache_root=root / "cache")

            first = pipeline.generate(video, config)
            second = pipeline.generate(video, config)

            self.assertEqual(first.status, "completed")
            self.assertEqual(second.status, "skipped")
            self.assertEqual(second.cue_count, 1)
            self.assertIn("Hello\n你好", video.with_suffix(".srt").read_text(encoding="utf-8-sig"))
            self.assertIn("Hello\\N你好", video.with_suffix(".ass").read_text(encoding="utf-8-sig"))
            report = json.loads(video.with_suffix(".movsub.json").read_text(encoding="utf-8"))
            self.assertEqual(report["cue_count"], 1)
            self.assertEqual(report["language"], "en")

    def test_reuses_asr_cache_when_translation_cache_is_missing(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            video = root / "movie.mp4"
            video.write_bytes(b"video")

            class CountingAsr(FakeAsr):
                calls = 0

                def transcribe(self, audio_path, language, **kwargs):
                    self.calls += 1
                    return super().transcribe(audio_path, language, **kwargs)

            asr = CountingAsr()
            pipeline = GenerationPipeline(FakeMedia(), asr, FakeTranslator())
            config = GenerationConfig(language="auto", force=True, cache_root=root / "cache")
            pipeline.generate(video, config)
            for path in root.glob("movie.*"):
                if path.suffix in {".srt", ".ass", ".json"}:
                    path.unlink()
            pipeline.generate(video, config)
            self.assertEqual(asr.calls, 1)


class EmbeddedPipelineTests(unittest.TestCase):
    def test_embedded_mode_leaves_only_mkv_beside_source(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            video = root / "movie.mp4"
            video.write_bytes(b"video")
            muxer = FakeMuxer()
            pipeline = GenerationPipeline(FakeMedia(), FakeAsr(), FakeTranslator(), muxer=muxer)
            result = pipeline.generate(
                video,
                GenerationConfig(
                    language="auto",
                    cache_root=root / "cache",
                    embedded=True,
                    export_srt=False,
                    export_ass=False,
                    export_report=False,
                ),
            )
            self.assertEqual(result.output_video, root / "movie_中字.mkv")
            self.assertTrue(result.output_video.is_file())
            self.assertFalse(video.with_suffix(".srt").exists())
            self.assertFalse(video.with_suffix(".ass").exists())
            self.assertFalse(video.with_suffix(".movsub.json").exists())
            self.assertTrue(result.cached_ass.is_file())
            self.assertEqual(muxer.calls[0][3], "en")

    def test_emits_real_pipeline_stages_and_preserves_cached_asr(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            video = root / "movie.mp4"
            video.write_bytes(b"video")
            events = []

            class CountingAsr(FakeAsr):
                calls = 0

                def transcribe(self, audio_path, language, **kwargs):
                    self.calls += 1
                    return super().transcribe(audio_path, language, **kwargs)

            asr = CountingAsr()
            pipeline = GenerationPipeline(FakeMedia(), asr, FakeTranslator(), muxer=FakeMuxer())
            config = GenerationConfig(
                cache_root=root / "cache",
                embedded=True,
                collision_policy="overwrite",
                export_srt=False,
                export_ass=False,
                export_report=False,
            )
            pipeline.generate(video, config, on_progress=events.append)
            pipeline.generate(video, config, on_progress=events.append)
            self.assertEqual(asr.calls, 1)
            stages = [event.stage for event in events]
            self.assertIn("audio", stages)
            self.assertIn("asr", stages)
            self.assertIn("translation", stages)
            self.assertIn("muxing", stages)
            self.assertIn("verifying", stages)
            self.assertEqual(events[-1].stage, "completed")

    def test_rejects_output_directory_without_source_size_plus_one_gibibyte(self):
        usage = type("Usage", (), {"free": 1024})()
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            source = root / "movie.mp4"
            source.write_bytes(b"video")
            with self.assertRaisesRegex(OSError, "free disk space"):
                ensure_output_space(
                    source,
                    root / "movie_中字.mkv",
                    disk_usage=lambda path: usage,
                )


if __name__ == "__main__":
    unittest.main()
