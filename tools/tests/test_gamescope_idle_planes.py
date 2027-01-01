import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


PATCH = Path(__file__).resolve().parents[2] / "tools/gamescope/patches/1000-skip-detached-child-planes.patch"


class IdlePlaneTest(unittest.TestCase):
    def test_only_repeated_empty_child_submissions_are_skipped(self):
        cxx = shutil.which(os.environ.get("CXX", "c++"))
        if not cxx:
            self.skipTest("a host C++ compiler is required")
        additions = []
        for line in PATCH.read_text().splitlines():
            if line.startswith("@@ "):
                additions.append([])
            elif line.startswith("+") and not line.startswith("+++"):
                additions[-1].append(line[1:])
        fields, present, commit = ("\n".join(lines) for lines in additions)
        source = r"""
#include <cassert>
#include <optional>

struct Plane {
    bool m_pSubsurface = true;
    int attaches = 0, detaches = 0, commits = 0;
    FIELDS

    void Present(std::optional<int> oState) {
        PRESENT
        if (oState) ++attaches;
        else ++detaches;
    }
    void Commit() {
        COMMIT
        ++commits;
    }
    void frame(std::optional<int> value) { Present(value); Commit(); }
};

int main() {
    Plane root, children[8];
    root.m_pSubsurface = false;
    for (int i=0; i<600; ++i) {
        root.frame(std::nullopt);
        for (auto &child : children) child.frame(std::nullopt);
    }
    assert(root.detaches == 600 && root.commits == 600);
    for (auto &child : children) assert(child.detaches == 1 && child.commits == 1);

    auto &p = children[1];
    p.frame(7);
    p.frame(7);
    assert(p.attaches == 2 && p.commits == 3);
    p.Present(std::nullopt);
    p.Present(std::nullopt);
    p.Commit();
    assert(p.commits == 4);
    const int count = p.detaches;
    p.frame(std::nullopt);
    assert(p.detaches == count && p.commits == 4);
    p.Present(std::nullopt);
    p.frame(9);
    assert(p.attaches == 3 && p.commits == 5);
    p.frame(std::nullopt);
    assert(p.detaches == count + 1 && p.commits == 6);
    p.Commit();
    assert(p.commits == 7);
    assert(children[0].commits == 1);

    // A pending buffer must still be cleared if a later present cancels it.
    Plane cancelled;
    cancelled.frame(std::nullopt);
    cancelled.Present(1);
    cancelled.Present(std::nullopt);
    cancelled.Commit();
    assert(cancelled.attaches == 1 && cancelled.detaches == 2 && cancelled.commits == 2);
    cancelled.frame(std::nullopt);
    assert(cancelled.detaches == 2 && cancelled.commits == 2);
    cancelled.Present(2);
    cancelled.Present(std::nullopt);
    cancelled.Present(3);
    cancelled.Commit();
    assert(cancelled.attaches == 3 && cancelled.detaches == 3 && cancelled.commits == 3);
    cancelled.frame(std::nullopt);
    assert(cancelled.detaches == 4 && cancelled.commits == 4);
}
""".replace("FIELDS", fields).replace("PRESENT", present).replace("COMMIT", commit)
        with tempfile.TemporaryDirectory() as folder:
            binary = Path(folder) / "planes"
            subprocess.run([cxx, "-std=c++17", "-Wall", "-Wextra", "-Werror", "-x", "c++", "-", "-o", str(binary)],
                           input=source, text=True, check=True, timeout=60)
            subprocess.run([str(binary)], check=True, timeout=10)
