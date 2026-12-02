"""Run with python scripts/test_custom_ui_atlas.py using a JDK on PATH."""
from pathlib import Path
import os
import struct
import subprocess
import tempfile
import unittest
import zipfile
import zlib

CHECK = Path(__file__).with_name("VerifyCustomUiAtlas.java")


def png(width, height):
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data))
    header = struct.pack(">IIBBBBB", width, height, 1, 0, 0, 0, 0)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header)
            + chunk(b"IDAT", zlib.compress(bytes(((width + 7) // 8 + 1) * height))) + chunk(b"IEND", b""))


class Atlas(unittest.TestCase):
    def audit(self, *packs):
        with tempfile.TemporaryDirectory() as temp:
            args = []
            for i, textures in enumerate(packs):
                pack = Path(temp) / f"{i}.zip"
                with zipfile.ZipFile(pack, "w") as out:
                    for name, size in textures.items():
                        out.writestr("Common/UI/Custom/" + name + ".png", png(*size))
                args.append(pack)
            java = Path(os.environ["JAVA_HOME"]) / "bin/java" if os.environ.get("JAVA_HOME") else "java"
            return subprocess.run([java, CHECK, *args], capture_output=True, text=True)

    def test_override_and_density_variants(self):
        result = self.audit({"A@2x": (8190, 8190), "A": (16, 16)}, {"A@2x": (32, 32), "B": (16, 16)})
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("2 textures", result.stdout)
        self.assertIn("8192 x 256", result.stdout)

    def test_combined_height_overflow(self):
        result = self.audit({"A": (8190, 8190)}, {"B": (1, 1)})
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("8192 x 16384", result.stdout)

    def test_padding_exceeds_width(self):
        result = self.audit({"A": (8191, 2)}, {"B": (1, 1)})
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("padded minimum GPU limit", result.stderr)


if __name__ == "__main__":
    unittest.main()
