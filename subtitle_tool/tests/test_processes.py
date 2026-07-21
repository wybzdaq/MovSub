import sys
import tempfile
import threading
import time
import unittest
from pathlib import Path

from movsub_gen.processes import ManagedProcessRunner
from movsub_gen.progress import CancellationToken, OperationCancelled


class ManagedProcessRunnerTests(unittest.TestCase):
    def test_streams_stdout_lines_and_returns_output(self):
        lines = []
        result = ManagedProcessRunner().run(
            [sys.executable, "-c", "print('one'); print('two')"],
            token=CancellationToken(),
            on_stdout_line=lines.append,
        )
        self.assertEqual(result.returncode, 0)
        self.assertEqual(lines, ["one", "two"])
        self.assertIn("one", result.stdout)

    def test_captures_stderr_and_nonzero_exit_code(self):
        result = ManagedProcessRunner().run(
            [sys.executable, "-c", "import sys; print('bad', file=sys.stderr); raise SystemExit(7)"],
            token=CancellationToken(),
        )
        self.assertEqual(result.returncode, 7)
        self.assertEqual(result.stderr, "bad")

    def test_cancellation_terminates_owned_process(self):
        runner = ManagedProcessRunner()
        token = CancellationToken()
        errors = []

        def target():
            try:
                runner.run(
                    [sys.executable, "-c", "import time; time.sleep(30)"],
                    token=token,
                )
            except Exception as error:
                errors.append(error)

        thread = threading.Thread(target=target)
        thread.start()
        time.sleep(0.25)
        token.cancel()
        thread.join(5)
        self.assertFalse(thread.is_alive())
        self.assertEqual(len(errors), 1)
        self.assertIsInstance(errors[0], OperationCancelled)

    def test_callback_failure_terminates_owned_process(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            marker = Path(temp_dir) / "child-survived"
            command = (
                "import pathlib,time; print('ready', flush=True); "
                "time.sleep(0.5); pathlib.Path(sys.argv[1]).write_text('alive')"
            )
            with self.assertRaisesRegex(RuntimeError, "callback failed"):
                ManagedProcessRunner().run(
                    [sys.executable, "-c", "import sys; " + command, str(marker)],
                    token=CancellationToken(),
                    on_stdout_line=lambda line: (_ for _ in ()).throw(
                        RuntimeError("callback failed")
                    ),
                )
            time.sleep(0.8)
            self.assertFalse(marker.exists())


if __name__ == "__main__":
    unittest.main()
