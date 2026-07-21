import tempfile
import unittest
from pathlib import Path

from movsub_gen.pipeline import GenerationConfig, GenerationResult
from movsub_gen.progress import GlobalRuntimeError, ProgressEvent
from movsub_gen.queue import VideoQueue


def completed_result(source: Path) -> GenerationResult:
    cache = source.parent / "cache"
    return GenerationResult(
        source,
        "completed",
        cache / "subtitles.srt",
        cache / "subtitles.ass",
        cache / "report.json",
        output_video=source.with_name(f"{source.stem}_中字.mkv"),
    )


class VideoQueueTests(unittest.TestCase):
    def test_add_sources_deduplicates_files_and_expands_folder(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            first = root / "a.mp4"
            second = root / "b.mkv"
            first.write_bytes(b"")
            second.write_bytes(b"")
            queue = VideoQueue()
            queue.add_sources([root, first], recursive=False)
            self.assertEqual([job.source.name for job in queue.jobs], ["a.mp4", "b.mkv"])

    def test_file_failure_continues_to_next_job(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            first = root / "a.mp4"
            second = root / "b.mp4"
            first.write_bytes(b"")
            second.write_bytes(b"")
            queue = VideoQueue()
            queue.add_sources([first, second], recursive=False)
            calls = []

            def process(source, config, on_progress, token):
                calls.append(source.name)
                if source == first:
                    raise ValueError("bad input")
                on_progress(ProgressEvent(source, "completed"))
                return completed_result(source)

            queue.run(process, GenerationConfig(embedded=True))
            self.assertEqual(calls, ["a.mp4", "b.mp4"])
            self.assertEqual([job.status for job in queue.jobs], ["failed", "completed"])

    def test_cancellation_stops_before_next_job(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            paths = [root / "a.mp4", root / "b.mp4"]
            for path in paths:
                path.write_bytes(b"")
            queue = VideoQueue()
            queue.add_sources(paths, recursive=False)

            def process(source, config, on_progress, token):
                queue.cancel_current()
                token.raise_if_cancelled()

            queue.run(process, GenerationConfig(embedded=True))
            self.assertEqual(queue.jobs[0].status, "cancelled")
            self.assertEqual(queue.jobs[1].status, "waiting")

    def test_global_runtime_failure_pauses_before_next_job(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            paths = [root / "a.mp4", root / "b.mp4"]
            for path in paths:
                path.write_bytes(b"")
            queue = VideoQueue()
            queue.add_sources(paths, recursive=False)

            def process(source, config, on_progress, token):
                raise GlobalRuntimeError("CUDA out of memory")

            queue.run(process, GenerationConfig(embedded=True))
            self.assertEqual(queue.jobs[0].status, "failed")
            self.assertIn("CUDA out of memory", queue.jobs[0].error)
            self.assertEqual(queue.jobs[1].status, "waiting")

    def test_queue_update_includes_video_position_and_real_stage_counts(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            source = Path(temp_dir) / "movie.mp4"
            source.write_bytes(b"")
            queue = VideoQueue()
            queue.add_sources([source], recursive=False)
            updates = []

            def process(source, config, on_progress, token):
                on_progress(ProgressEvent(source, "translation", 4, 10))
                return completed_result(source)

            queue.run(
                process,
                GenerationConfig(embedded=True),
                on_update=updates.append,
                clock=iter([0.0, 2.5, 3.0]).__next__,
            )
            translation = next(item for item in updates if item.job.stage == "translation")
            self.assertEqual((translation.job_index, translation.job_total), (1, 1))
            self.assertEqual((translation.job.current, translation.job.total), (4, 10))
            self.assertEqual(translation.job.elapsed_seconds, 2.5)


if __name__ == "__main__":
    unittest.main()
