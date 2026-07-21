import unittest
from pathlib import Path

from movsub_gen.progress import (
    CancellationToken,
    GlobalRuntimeError,
    OperationCancelled,
    ProgressEvent,
)


class ProgressEventTests(unittest.TestCase):
    def test_rejects_invalid_counts(self):
        with self.assertRaisesRegex(ValueError, "current"):
            ProgressEvent(Path("movie.mkv"), "translation", current=2, total=1)

    def test_accepts_real_media_time(self):
        event = ProgressEvent(Path("movie.mkv"), "muxing", current=1250, total=5000)
        self.assertEqual(event.percent, 25)

    def test_zero_total_has_no_fabricated_percentage(self):
        event = ProgressEvent(Path("movie.mkv"), "asr", current=0, total=0)
        self.assertIsNone(event.percent)


class CancellationTokenTests(unittest.TestCase):
    def test_cancel_is_sticky_and_raises_domain_exception(self):
        token = CancellationToken()
        self.assertFalse(token.cancelled)
        token.cancel()
        self.assertTrue(token.cancelled)
        with self.assertRaises(OperationCancelled):
            token.raise_if_cancelled()

    def test_global_runtime_error_is_distinct_from_cancellation(self):
        self.assertTrue(issubclass(GlobalRuntimeError, RuntimeError))
        self.assertFalse(issubclass(GlobalRuntimeError, OperationCancelled))


if __name__ == "__main__":
    unittest.main()
