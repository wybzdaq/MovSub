import tempfile
import unittest
from pathlib import Path

from movsub_gen.mux import MkvMuxer, MuxError, choose_output
from movsub_gen.processes import ProcessResult
from movsub_gen.progress import CancellationToken


class FakeRunner:
    def __init__(self, results):
        self.results = iter(results)
        self.commands = []

    def run(self, command, **kwargs):
        self.commands.append(command)
        if Path(command[0]).name == "ffmpeg" and str(command[-1]).endswith(".tmp.mkv"):
            Path(command[-1]).write_bytes(b"muxed")
            callback = kwargs.get("on_stdout_line")
            if callback:
                callback("out_time_us=500000")
        return next(self.results)


class OutputNamingTests(unittest.TestCase):
    def test_default_output_is_sibling_chinese_mkv(self):
        decision = choose_output(Path("D:/Videos/movie.mp4"), None, "skip")
        self.assertEqual(decision.path, Path("D:/Videos/movie_中字.mkv"))
        self.assertFalse(decision.skip)

    def test_existing_output_is_skipped_by_default(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            source = root / "movie.mp4"
            source.write_bytes(b"source")
            expected = root / "movie_中字.mkv"
            expected.write_bytes(b"old")
            self.assertTrue(choose_output(source, None, "skip").skip)

    def test_auto_number_never_selects_existing_path(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            source = root / "movie.mp4"
            source.write_bytes(b"source")
            (root / "movie_中字.mkv").write_bytes(b"old")
            decision = choose_output(source, None, "auto-number")
            self.assertEqual(decision.path.name, "movie_中字 (2).mkv")
            self.assertFalse(decision.skip)


class MuxerTests(unittest.TestCase):
    def test_existing_output_is_valid_only_with_video_and_default_bilingual_ass(self):
        report = ProcessResult(
            0,
            '{"streams":[{"codec_type":"video","codec_name":"h264"},{"codec_type":"subtitle","codec_name":"ass","tags":{"language":"chi","title":"中英双语"},"disposition":{"default":1}}]}',
            "",
        )
        runner = FakeRunner([report])
        with tempfile.TemporaryDirectory() as temp_dir:
            output = Path(temp_dir) / "movie_中字.mkv"
            output.write_bytes(b"mkv")
            self.assertTrue(MkvMuxer("ffmpeg", "ffprobe", runner).is_valid_embedded_output(output))

    def test_mux_maps_all_source_streams_and_marks_new_ass_default(self):
        probe_source = ProcessResult(
            0,
            '{"streams":[{"codec_type":"video","codec_name":"h264"},{"codec_type":"audio","codec_name":"aac"}]}',
            "",
        )
        probe_output = ProcessResult(
            0,
            '{"streams":[{"codec_type":"video","codec_name":"h264"},{"codec_type":"audio","codec_name":"aac"},{"codec_type":"subtitle","codec_name":"ass","tags":{"language":"chi","title":"中英双语"},"disposition":{"default":1}}]}',
            "",
        )
        runner = FakeRunner([probe_source, ProcessResult(0, "progress=end", ""), probe_output])
        progress = []
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            source = root / "movie.mp4"
            ass = root / "subtitle.ass"
            destination = root / "movie_中字.mkv"
            source.write_bytes(b"source")
            ass.write_text("[Script Info]", encoding="utf-8")
            result = MkvMuxer("ffmpeg", "ffprobe", runner).mux(
                source,
                ass,
                destination,
                "en",
                duration_ms=1000,
                on_progress=lambda current, total: progress.append((current, total)),
                token=CancellationToken(),
            )
            self.assertEqual(result, destination)
            self.assertTrue(destination.is_file())
        mux_command = runner.commands[1]
        self.assertIn("-map", mux_command)
        self.assertIn("0", mux_command)
        self.assertIn("1:0", mux_command)
        self.assertIn("-c", mux_command)
        self.assertIn("copy", mux_command)
        self.assertIn("title=中英双语", mux_command)
        self.assertEqual(progress, [(500, 1000), (1000, 1000)])

    def test_failed_verification_never_replaces_existing_destination(self):
        source_probe = ProcessResult(
            0,
            '{"streams":[{"codec_type":"video","codec_name":"h264"}]}',
            "",
        )
        bad_probe = ProcessResult(0, '{"streams":[]}', "")
        runner = FakeRunner([source_probe, ProcessResult(0, "", ""), bad_probe])
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            source = root / "movie.mp4"
            ass = root / "subtitle.ass"
            destination = root / "movie_中字.mkv"
            source.write_bytes(b"source")
            ass.write_text("[Script Info]", encoding="utf-8")
            destination.write_bytes(b"valid-old")
            with self.assertRaises(MuxError):
                MkvMuxer("ffmpeg", "ffprobe", runner).mux(
                    source,
                    ass,
                    destination,
                    "en",
                    duration_ms=1000,
                    token=CancellationToken(),
                )
            self.assertEqual(destination.read_bytes(), b"valid-old")
            self.assertEqual(list(root.glob(".*.tmp.mkv")), [])


if __name__ == "__main__":
    unittest.main()
