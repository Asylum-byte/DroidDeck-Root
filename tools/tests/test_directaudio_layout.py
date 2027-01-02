import pathlib
import subprocess
import tempfile
import unittest

HEADER = pathlib.Path('tools/directaudio/da_layout.h').resolve()

HARNESS = r'''
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include "HEADER"

int main(int argc, char **argv) {
    uint32_t from = strtoul(argv[2], NULL, 0), to = argc > 3 ? strtoul(argv[3], NULL, 0) : 0;
    struct da_remix m;
    int in, out;

    if (argv[1][0] == 'l') { printf("0x%x\n", da_layout_or_stereo(from)); return 0; }
    if (argv[1][0] == 's') {
        float frame[2 * DA_MAX_CHANNELS] = { 0 };
        frame[da_channels(from) + da_channel_of(from, to)] = -0.01f;
        printf("%d\n", da_has_surround(frame, 2, from));
        return 0;
    }
    if (argv[1][0] == 'k') {
        float x[] = { 0.7f, -0.75f, 1.0f, -8.0f };
        da_limit(x, 4);
        printf("%.4f %.4f %.4f %.4f\n", x[0], x[1], x[2], x[3]);
        return 0;
    }
    da_remix_init(&m, from, to);
    for (in = 0; in < m.from_channels; in++) {
        float frames[2 * DA_MAX_CHANNELS] = { 0 }, mixed[2 * DA_MAX_CHANNELS] = { 0 };
        frames[m.from_channels + in] = 1.0f;
        da_remix_add(&m, frames, mixed, 2);
        for (out = 0; out < m.to_channels; out++) {
            if (mixed[out] != 0.0f) return 1;
            printf("%.4f ", mixed[m.to_channels + out]);
        }
        printf("\n");
    }
    return 0;
}
'''

STEREO, QUAD, FIVE, FIVE_SIDE, SEVEN = 0x3, 0x33, 0x3f, 0x60f, 0x63f
SEVEN_FOUR = SEVEN | 0x1000 | 0x4000 | 0x8000 | 0x20000
HALF = 0.7071


class DirectAudioLayoutTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.dir = tempfile.TemporaryDirectory()
        source = pathlib.Path(cls.dir.name, 'layout.c')
        source.write_text(HARNESS.replace('HEADER', str(HEADER)))
        cls.binary = str(source.with_suffix(''))
        subprocess.run(['cc', '-O2', '-Wall', '-Werror', str(source), '-o', cls.binary, '-lm'], check=True)

    @classmethod
    def tearDownClass(cls):
        cls.dir.cleanup()

    def run_layout(self, *args):
        return subprocess.run([self.binary, *map(str, args)], check=True, capture_output=True, text=True).stdout

    def remix(self, source, target):
        return [[float(gain) for gain in row.split()] for row in self.run_layout('remix', source, target).splitlines()]

    def test_the_same_layout_passes_through(self):
        for mask in (STEREO, QUAD, FIVE, FIVE_SIDE, SEVEN, SEVEN_FOUR):
            channels = bin(mask).count('1')
            self.assertEqual(self.remix(mask, mask),
                             [[1.0 if i == o else 0.0 for o in range(channels)] for i in range(channels)])

    def test_folding_to_stereo_puts_centre_and_surrounds_three_decibels_down_and_drops_the_bass_channel(self):
        left, right, both, none = [HALF, 0], [0, HALF], [HALF, HALF], [0, 0]
        self.assertEqual(self.remix(FIVE, STEREO), [[1, 0], [0, 1], both, none, left, right])
        self.assertEqual(self.remix(FIVE_SIDE, STEREO), [[1, 0], [0, 1], both, none, left, right])
        self.assertEqual(self.remix(SEVEN, STEREO), [[1, 0], [0, 1], both, none, left, right, left, right])
        self.assertEqual(self.remix(QUAD, STEREO), [[1, 0], [0, 1], left, right])

    def test_stereo_only_ever_fills_the_front_pair(self):
        self.assertEqual(self.remix(STEREO, SEVEN), [[1] + [0] * 7, [0, 1] + [0] * 6])

    def test_mono_plays_from_the_front_pair_at_full_level(self):
        self.assertEqual(self.remix(0x4, STEREO), [[1, 1]])
        self.assertEqual(self.remix(0x4, SEVEN), [[1, 1] + [0] * 6])

    def test_missing_surrounds_go_to_the_ones_beside_them(self):
        self.assertEqual(self.remix(SEVEN, FIVE)[6:], [[0, 0, 0, 0, 1, 0], [0, 0, 0, 0, 0, 1]])
        self.assertEqual(self.remix(FIVE, FIVE_SIDE)[4:], [[0, 0, 0, 0, 1, 0], [0, 0, 0, 0, 0, 1]])

    def test_no_position_but_the_bass_is_lost_in_any_fold(self):
        for target in (STEREO, QUAD, FIVE, FIVE_SIDE, SEVEN):
            for bit, row in enumerate(self.remix(0x3ffff, target)):
                if bit != 3 or target & 0x8:
                    self.assertGreater(sum(row), 0, (hex(target), bit))

    def test_a_layout_without_a_front_pair_or_with_unknown_positions_is_stereo(self):
        for mask, layout in ((SEVEN, SEVEN), (0, STEREO), (0x4, STEREO), (0x3c, STEREO), (0x40003, STEREO)):
            self.assertEqual(int(self.run_layout('layout', mask), 16), layout)

    def test_surround_is_what_the_front_cannot_place(self):
        for position, heard in ((0x1, 0), (0x2, 0), (0x4, 0), (0x8, 1), (0x10, 1), (0x20, 1), (0x200, 1), (0x400, 1)):
            self.assertEqual(int(self.run_layout('surround', SEVEN, position)), heard, hex(position))

    def test_the_limiter_leaves_everything_below_the_knee_alone(self):
        low, knee, full, over = map(float, self.run_layout('knee', 0).split())
        self.assertEqual((low, knee), (0.7, -0.75))
        self.assertTrue(0.75 < full < 1.0)
        self.assertTrue(-1.0 < over < -0.98)

    def test_snapshot_restore_finds_the_hello_behind_a_ring_of_any_layout(self):
        snap = pathlib.Path('tools/snapshot/ddsnap.c').read_text()
        defines = '\n'.join(line for line in snap.splitlines()
                            if line.startswith(('#define DA_RING_HEADER ', '#define DA_HELLO_SIZE ')))
        source = pathlib.Path(self.dir.name, 'ring.c')
        source.write_text('#include "%s"\n%s\n' % (pathlib.Path('tools/directaudio/sink/da_relay_proto.h').resolve(), defines) +
                          '_Static_assert(sizeof(struct da_ring) == DA_RING_HEADER, "");\n'
                          '_Static_assert(sizeof(struct da_hello) == DA_HELLO_SIZE, "");\n'
                          '_Static_assert(offsetof(struct da_ring, cap_frames) == 2 * 4 && offsetof(struct da_ring, channels) == 4 * 4, "");\n')
        subprocess.run(['cc', '-fsyntax-only', str(source)], check=True)
        self.assertIn('(off_t)head[2] * head[4] * sizeof(float)', snap)


if __name__ == '__main__':
    unittest.main()
