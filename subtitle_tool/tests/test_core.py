import json
import tempfile
import unittest
from pathlib import Path

from movsub_gen.cache import StageCache, build_fingerprint
from movsub_gen.models import SubtitleCue
from movsub_gen.subtitles import render_ass, render_srt


class SubtitleCueTests(unittest.TestCase):
    def test_rejects_non_positive_duration(self):
        with self.assertRaisesRegex(ValueError, "end_ms"):
            SubtitleCue(start_ms=1000, end_ms=1000, source_text="hello")

    def test_json_round_trip_preserves_bilingual_text(self):
        cue = SubtitleCue(1234, 5678, "Hello", "你好", "en")
        self.assertEqual(SubtitleCue.from_dict(cue.to_dict()), cue)


class SubtitleRenderingTests(unittest.TestCase):
    def setUp(self):
        self.cues = [
            SubtitleCue(1234, 5678, "Hello", "你好", "en"),
            SubtitleCue(6000, 7001, "World", "世界", "en"),
        ]

    def test_srt_is_utf8_ready_and_source_precedes_chinese(self):
        self.assertEqual(
            render_srt(self.cues),
            "1\n00:00:01,234 --> 00:00:05,678\nHello\n你好\n\n"
            "2\n00:00:06,000 --> 00:00:07,001\nWorld\n世界\n",
        )

    def test_ass_escapes_newlines_and_contains_dialogues(self):
        rendered = render_ass(self.cues)
        self.assertIn("PlayResX: 1920", rendered)
        self.assertIn("Dialogue: 0,0:00:01.23,0:00:05.68,Bilingual,,0,0,0,,Hello\\N你好", rendered)
        self.assertIn("Style: Bilingual", rendered)


class CacheTests(unittest.TestCase):
    def test_fingerprint_is_stable_and_changes_with_config(self):
        first = build_fingerprint({"language": "ja", "model": "qwen"})
        second = build_fingerprint({"model": "qwen", "language": "ja"})
        changed = build_fingerprint({"language": "en", "model": "qwen"})
        self.assertEqual(first, second)
        self.assertNotEqual(first, changed)

    def test_stage_cache_round_trips_json_and_rejects_wrong_fingerprint(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            cache = StageCache(Path(temp_dir))
            cache.save("asr", "abc", {"cues": [{"source_text": "x"}]})
            self.assertEqual(cache.load("asr", "abc"), {"cues": [{"source_text": "x"}]})
            self.assertIsNone(cache.load("asr", "different"))
            on_disk = json.loads((Path(temp_dir) / "asr.json").read_text(encoding="utf-8"))
            self.assertEqual(on_disk["fingerprint"], "abc")


if __name__ == "__main__":
    unittest.main()
