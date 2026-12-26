import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]


@unittest.skipUnless(sys.platform == "linux", "Linux only")
class InstallTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.home, self.source = Path(temp.name) / "it's \"home\"", Path(temp.name) / "source"
        self.home.mkdir(0o700)
        for name in ("assets/icon.svg", "linux", "desktop"):
            (self.source / name).parent.mkdir(parents=True, exist_ok=True)
            (shutil.copytree if (ROOT / name).is_dir() else shutil.copy2)(ROOT / name, self.source / name)
        self.app, self.link = self.home / "data/quickjot/app", self.home / ".local/bin/quickjot"

    def build(self, status):
        """Stand-ins for the binaries. The launcher records what it was asked and the resident reports `status`."""
        folder = self.source / "native/build"
        folder.mkdir(parents=True, exist_ok=True)
        (folder / "quickjot-launch").write_text('#!/bin/sh\necho "$@" >> "$HOME/calls"\n')
        (folder / "quickjot-resident").write_text(f"#!/bin/sh\nexit {status}\n")

    def run_python(self, script, *args):
        subprocess.run([sys.executable, script, *args], check=True, stdout=subprocess.DEVNULL, env={
            **os.environ, "HOME": str(self.home), "XDG_DATA_HOME": str(self.home / "data"), "XDG_CONFIG_HOME": str(self.home / "config"),
            "XDG_RUNTIME_DIR": str(self.home), "XDG_CURRENT_DESKTOP": "", "QT_QPA_PLATFORM": "offscreen"})

    def install(self):
        self.run_python(self.source / "linux/install.py", "--no-start")
        return self.link.resolve().name

    def test_links_what_runs_and_changes_its_mind(self):
        self.assertEqual(self.install(), "launch")
        self.build(0)
        self.assertEqual(self.install(), "quickjot-launch")
        self.assertEqual(self.install(), "quickjot-launch")
        self.assertEqual((self.home / "calls").read_text(), "--quit\n")
        self.build(1)
        self.assertEqual(self.install(), "launch")
        self.assertFalse(list(self.app.glob("quickjot-*")))
        self.build(0)
        self.assertEqual(self.install(), "quickjot-launch")
        self.run_python(self.app / "uninstall.py")
        self.assertFalse(self.link.is_symlink() or self.app.exists())

    def test_leaves_a_foreign_command_alone(self):
        self.build(0)
        self.link.parent.mkdir(parents=True)
        self.link.write_text("mine")
        with self.assertRaises(subprocess.CalledProcessError):
            self.install()
        self.assertEqual(self.link.read_text(), "mine")


if __name__ == "__main__":
    unittest.main()
