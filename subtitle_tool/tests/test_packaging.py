import unittest
from pathlib import Path


class PortablePackagingTests(unittest.TestCase):
    def test_llama_runtime_manifest_includes_mtmd_dependency(self):
        tool_root = Path(__file__).resolve().parents[1]
        build_script = (tool_root / "packaging" / "build-portable.ps1").read_text(
            encoding="utf-8"
        )

        self.assertIn('"mtmd.dll"', build_script)


if __name__ == "__main__":
    unittest.main()
