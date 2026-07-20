import json
import tempfile
import unittest
from array import array
from pathlib import Path

from movsub_gen.asr import FunAsrNanoRecognizer, detect_speech_regions
from movsub_gen.models import SubtitleCue
from movsub_gen.pipeline import GenerationConfig, GenerationPipeline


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
    def extract_audio(self, source, destination):
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(b"wave")


class FakeAsr:
    model_id = "fake-asr-v1"

    def transcribe(self, audio_path, language):
        return [SubtitleCue(0, 1000, "Hello", language="en")]


class FakeTranslator:
    model_id = "fake-qwen-v1"

    def translate(self, cues, source_language):
        cue = cues[0]
        return [SubtitleCue(cue.start_ms, cue.end_ms, cue.source_text, "你好", "en")]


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

                def transcribe(self, audio_path, language):
                    self.calls += 1
                    return super().transcribe(audio_path, language)

            asr = CountingAsr()
            pipeline = GenerationPipeline(FakeMedia(), asr, FakeTranslator())
            config = GenerationConfig(language="auto", force=True, cache_root=root / "cache")
            pipeline.generate(video, config)
            for path in root.glob("movie.*"):
                if path.suffix in {".srt", ".ass", ".json"}:
                    path.unlink()
            pipeline.generate(video, config)
            self.assertEqual(asr.calls, 1)


if __name__ == "__main__":
    unittest.main()
