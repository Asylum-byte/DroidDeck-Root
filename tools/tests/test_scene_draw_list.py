import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


SRC = Path(__file__).resolve().parents[2] / "app/src/main/cpp/waylandcomp/src"


class SceneDrawListTest(unittest.TestCase):
    def test_inline_cursor_and_heap_growth_preserve_existing_draws(self):
        cc = shutil.which(os.environ.get("CC", "cc"))
        if not cc:
            self.skipTest("a host C compiler is required")
        header = (SRC / "vk_present.h").read_text()
        source = (SRC / "compositor.c").read_text()
        start = header.index("struct vkp_draw {")
        draw = header[start:header.index("\n};", start) + 3]
        start = source.index("struct draw_list {")
        end = source.index("\n}", source.index("static int draw_reserve(", start)) + 2
        program = r"""
#include <assert.h>
#include <limits.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

static int fail, calls;
static void *resize(void *p, size_t n) {
    calls++;
    return fail ? NULL : realloc(p, n);
}
#define realloc resize
DRAW
LIST

int main(void) {
    struct draw_list dl;
    draw_list_init(&dl);
    for (int i = 0; i < 100; ++i) {
        if (i == 31 || i == 63) {
            struct vkp_draw *old = dl.d;
            fail = 1;
            assert(!draw_reserve(&dl, 2));
            assert(dl.d == old && dl.n == i && dl.cap == i + 1);
            fail = 0;
            assert(draw_reserve(&dl, 2));
        }
        assert(draw_reserve(&dl, 1));
        if (i < 31) assert(calls == 0 && dl.d == dl.local);
        dl.d[dl.n++] = (struct vkp_draw){.dx = i};
    }
    assert(!draw_reserve(&dl, INT_MAX));
    for (int i = 0; i < dl.n; ++i) assert(dl.d[i].dx == i);
    assert(dl.d != dl.local);
    free(dl.d);
}
""".replace("DRAW", draw).replace("LIST", source[start:end])
        with tempfile.TemporaryDirectory() as tmp:
            binary = Path(tmp) / "draw-list"
            subprocess.run([cc, "-std=c11", "-Wall", "-Wextra", "-Werror", "-O2", "-x", "c", "-",
                            "-o", str(binary)], input=program, text=True, check=True, timeout=60)
            subprocess.run([str(binary)], check=True, timeout=10)
