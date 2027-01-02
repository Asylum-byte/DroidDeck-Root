import re
import unittest
from collections import Counter
from pathlib import Path

PATCHES = Path(__file__).resolve().parents[1] / "fex/patches"


def changes():
    for patch in sorted(PATCHES.glob("*.patch")):
        parts = re.split(r"^diff --git a/(\S+) \S+\n", patch.read_text(), flags=re.M)
        for path, text in zip(parts[1::2], parts[2::2]):
            for line in text.split("\n-- \n")[0].splitlines():
                if line[:1] in ("+", "-") and not line.startswith(("+++", "---")):
                    yield path, line[0], line[1:]


class NoExecRetryStateTest(unittest.TestCase):
    def test_windows_modules_gain_no_thread_local_data(self):
        left = Counter()
        for path, sign, text in changes():
            if path.startswith("Source/Windows/") and "thread_local" in text:
                left[path, text.strip()] += 1 if sign == "+" else -1
        self.assertEqual({key: count for key, count in left.items() if count > 0}, {})

    def test_the_retry_counter_lives_with_the_fex_thread(self):
        [patch] = PATCHES.glob("0075-*.patch")
        text = patch.read_text()
        for line in ("+  uint64_t LastNoExecRIP {};", "+  uint32_t NoExecRetries {};", "+  auto* Data = GetFrontendThreadData(Thread);"):
            self.assertIn(line, text)


if __name__ == "__main__":
    unittest.main()
