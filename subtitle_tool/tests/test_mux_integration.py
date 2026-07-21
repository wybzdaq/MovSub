import hashlib
import json
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from movsub_gen.models import SubtitleCue
from movsub_gen.mux import MkvMuxer
from movsub_gen.progress import CancellationToken
from movsub_gen.subtitles import render_ass


class MuxIntegrationTests(unittest.TestCase):
    def test_real_mux_copies_source_and_adds_default_ass(self):
        ffmpeg = shutil.which("ffmpeg")
        ffprobe = shutil.which("ffprobe")
        if not ffmpeg or not ffprobe:
            self.skipTest("ffmpeg and ffprobe are required")

        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            source = root / "source.mp4"
            ass = root / "subtitle.ass"
            output = root / "source_中字.mkv"
            subprocess.run(
                [
                    ffmpeg,
                    "-hide_banner",
                    "-loglevel",
                    "error",
                    "-f",
                    "lavfi",
                    "-i",
                    "color=c=black:s=320x180:d=2",
                    "-f",
                    "lavfi",
                    "-i",
                    "sine=frequency=440:duration=2",
                    "-c:v",
                    "libx264",
                    "-c:a",
                    "aac",
                    "-shortest",
                    str(source),
                ],
                check=True,
                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
            )
            source_hash = hashlib.sha256(source.read_bytes()).hexdigest()
            ass.write_text(
                render_ass([SubtitleCue(0, 1500, "Hello", "你好", "en")]),
                encoding="utf-8-sig",
            )

            MkvMuxer(ffmpeg, ffprobe).mux(
                source,
                ass,
                output,
                "en",
                duration_ms=2000,
                token=CancellationToken(),
            )

            self.assertEqual(
                hashlib.sha256(source.read_bytes()).hexdigest(),
                source_hash,
            )
            self.assertTrue(output.is_file())
            self.assertFalse((root / "source.srt").exists())
            payload = json.loads(
                subprocess.run(
                    [
                        ffprobe,
                        "-v",
                        "error",
                        "-show_streams",
                        "-of",
                        "json",
                        str(output),
                    ],
                    capture_output=True,
                    text=True,
                    encoding="utf-8",
                    check=True,
                    creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
                ).stdout
            )
            streams = payload["streams"]
            self.assertEqual(
                [item["codec_name"] for item in streams[:2]],
                ["h264", "aac"],
            )
            subtitle = streams[-1]
            self.assertEqual(subtitle["codec_name"], "ass")
            self.assertEqual(subtitle["tags"]["language"], "chi")
            self.assertEqual(subtitle["tags"]["title"], "中英双语")
            self.assertEqual(subtitle["disposition"]["default"], 1)


if __name__ == "__main__":
    unittest.main()
