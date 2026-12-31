"""Which game frames ask SurfaceFlinger for a time: sc_layer.c's own apply_present_time."""
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from test_vk_pending_completion import function

ROOT = Path(__file__).resolve().parents[2]
LAYER = ROOT / 'app/src/main/cpp/waylandcomp/src/sc_layer.c'

HARNESS = r'''
#include <assert.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>

typedef struct ASurfaceTransaction ASurfaceTransaction;
static int64_t asked;
static int asks;
static void ask(ASurfaceTransaction *tx, int64_t at) { (void)tx; asked = at; asks++; }
static struct { void (*setDesiredPresentTime)(ASurfaceTransaction *, int64_t); } api = {ask};

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER, g_timeline_lock = PTHREAD_MUTEX_INITIALIZER;
static int64_t g_planned_next_ns, g_cadence_target_ns, g_cadence_gap_ns = 20000000, g_cut_next_ns, g_game_applied_ns;
static const int64_t g_timeline_present_ns = 1016000000, g_timeline_deadline_ns = 1010000000, g_timeline_period_ns = 16000000;
static int g_timeline_late, g_group_index, g_group_frames = 1, g_group_cut, g_showing_queued;
static unsigned g_stat_aimed_later, g_stat_aimed_next, g_stat_aimed_even;
static int64_t now_ns(void) { return 1000000000; }
static int held;
static int64_t g_group_due_ns, g_game_target_ns;
static int64_t cadence_target(int64_t now, int64_t earliest, int64_t period, int64_t stall) {
    (void)now; (void)stall;
    return earliest + held * period;
}
static int64_t group_start(int64_t earliest, int64_t period) { (void)period; return earliest; }
static int64_t separate_present_target(int64_t target, int64_t period, int64_t gap, int ordinary) {
    (void)period; (void)gap; (void)ordinary;
    return target;
}

@CODE@

static int64_t since = 1000000000;
static int asks_for(int game, int unfinished) {
    asks = 0;
    g_game_applied_ns = now_ns() - since;
    apply_present_time(NULL, game, unfinished);
    return asks;
}

int main(void) {
    /* Finished frames and the other layers are aimed at a refresh. */
    assert(asks_for(1, 0) == 1 && asked == 1016000000 - 8000000);
    assert(asks_for(0, 0) == 1);
    /* An unfinished game frame goes into SurfaceFlinger's own queue. */
    assert(asks_for(1, 1) == 0);
    assert(g_stat_aimed_next + g_stat_aimed_later == 2);
    /* A game that shows a frame every second refresh keeps its even step. One that shows every refresh does not wait. */
    held = 1;
    assert(asks_for(1, 1) == 0 && g_stat_aimed_even == 0);
    g_cadence_gap_ns = 33000000;
    assert(asks_for(1, 1) == 1 && asked == 1032000000 - 8000000 && g_stat_aimed_even == 1);
    held = 0;
    assert(asks_for(1, 1) == 0);
    /* A slow game's frame close behind the one before it waits its turn in that queue too, finished or not. */
    since = 20000000;
    assert(asks_for(1, 0) == 0 && asks_for(0, 0) == 1);
    /* One due two refreshes after that frame cannot replace it, so it keeps its time and does not show early. */
    held = 2;
    assert(asks_for(1, 0) == 1 && asked == 1048000000 - 8000000);
    assert(asks_for(1, 0) == 0);
    held = 0;
    since = 28000000;
    assert(asks_for(1, 0) == 1);
    g_cadence_gap_ns = 16000000;
    since = 12000000;
    assert(asks_for(1, 0) == 1);
    g_cadence_gap_ns = 33000000;
    /* Generated and queued frames keep their planned times. */
    g_planned_next_ns = 1048000000;
    assert(asks_for(1, 1) == 1 && asked == 1048000000 - 8000000);
    g_showing_queued = 1;
    assert(asks_for(1, 1) == 1);
    g_showing_queued = 0;
    g_group_frames = 2;
    assert(asks_for(1, 1) == 1);
    return 0;
}
'''


GROUPS = r'''
#include <assert.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>

typedef struct ASurfaceTransaction ASurfaceTransaction;
static int64_t asked;
static void ask(ASurfaceTransaction *tx, int64_t at) { (void)tx; asked = at; }
static struct { void (*setDesiredPresentTime)(ASurfaceTransaction *, int64_t); } api = {ask};

#define PERIOD 8333333LL
static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER, g_timeline_lock = PTHREAD_MUTEX_INITIALIZER;
static int64_t g_cadence_seen_ns, g_cadence_target_ns, g_cadence_gap_ns, g_cut_next_ns, g_game_applied_ns;
static int64_t g_timeline_present_ns, g_timeline_deadline_ns, g_timeline_period_ns = PERIOD, now = 1000 * PERIOD;
static int g_timeline_late, g_group_index, g_group_frames = 1, g_group_cut, g_showing_queued;
static unsigned g_stat_aimed_later, g_stat_aimed_next, g_stat_aimed_even;
static int64_t now_ns(void) { return now; }

@CODE@

/* Shows groups of two pictures that arrive the given numbers of refreshes apart, and returns the longest and shortest
 * times between the pictures' refreshes, and the longest wait for the display. */
static void show(const int *apart, int kinds, int groups, int *longest, int *shortest, int *wait) {
    int64_t last = 0;
    *longest = *wait = 0; *shortest = 1000;
    for (int i = 0; i < groups; i++) {
        now += apart[i % kinds] * PERIOD;
        g_timeline_deadline_ns = now + PERIOD / 2;
        g_timeline_present_ns = now + 2 * PERIOD;
        g_group_index = 0; g_group_frames = 2;
        for (int k = 0; k < 2; k++) {
            apply_present_time(NULL, 1, 0);
            const int64_t shown = asked + PERIOD / 2;
            const int step = (int)((shown - last + PERIOD / 2) / PERIOD), late = (int)((shown - g_timeline_present_ns) / PERIOD);
            if (i > groups / 2) {
                if (step > *longest) *longest = step;
                if (step < *shortest) *shortest = step;
                if (!k && late > *wait) *wait = late;
            }
            last = shown;
        }
    }
}

/* Shows a picture a refresh, in groups of so many, each group ready well before its deadline, then some ready only slack
 * before it: the refreshes between the last of those and the well timed ones, less those it would have taken. */
static int repeats_after(int64_t slack, int groups, int pictures) {
    int64_t last = 0, start = 0;
    g_group_index = 0; g_group_due_ns = 0;
    now += 100 * PERIOD;
    const int64_t first = now;
    for (int i = 1; i <= 60 + groups; i++) {
        if (i == 61) last = start;
        g_timeline_deadline_ns = first + i * pictures * PERIOD;
        g_timeline_present_ns = g_timeline_deadline_ns + PERIOD;
        now = g_timeline_deadline_ns - (i > 60 ? slack : PERIOD * 3 / 4);
        g_group_frames = pictures;
        for (int k = 0; k < pictures; k++) {
            apply_present_time(NULL, 1, 0);
            if (k == 0) start = asked;
        }
    }
    return (int)((start - last + PERIOD / 2) / PERIOD) - groups * pictures;
}

int main(void) {
    int longest, shortest, wait;
    /* Even game frames: evenly spread, and nothing waits. */
    show((const int[]){4}, 1, 200, &longest, &shortest, &wait);
    assert(longest == 2 && shortest == 2 && wait == 0);
    /* The rhythm of a game at 24 frames a second with one long wait in four. */
    show((const int[]){9, 1, 5, 5}, 4, 400, &longest, &shortest, &wait);
    assert(longest <= 4 && shortest >= 1 && wait <= 3);
    /* An early group behind one that waited, and a pace close to a picture for every refresh: no picture is lost. */
    show((const int[]){1, 3, 6, 2}, 4, 2000, &longest, &shortest, &wait);
    assert(shortest >= 1 && wait <= 3);
    show((const int[]){2, 2, 2, 4}, 4, 2000, &longest, &shortest, &wait);
    assert(shortest >= 1 && wait <= 3);
    /* As many pictures as refreshes: one on each, without falling behind. */
    show((const int[]){2}, 1, 400, &longest, &shortest, &wait);
    assert(longest == 1 && shortest == 1 && wait == 0);
    /* The same with frames up to a refresh early or late: one refresh at most. */
    show((const int[]){2, 3, 1, 2}, 4, 400, &longest, &shortest, &wait);
    assert(wait <= 1 && longest <= 2);
    /* More pictures than refreshes: nothing waits longer than a refresh. */
    show((const int[]){1}, 1, 200, &longest, &shortest, &wait);
    assert(wait <= 1);
    /* A game that shows every refresh: one frame ready just before the deadline still gets the next refresh. */
    assert(repeats_after(PERIOD / 10, 1, 1) == 0);
    /* Ready too close to the deadline, it gets the one after. */
    assert(repeats_after(PERIOD / 50, 1, 1) == 1);
    /* A game that stays close to the deadline moves back by one refresh, once. */
    for (int pictures = 4; pictures; pictures /= 2)
        assert(repeats_after(PERIOD / 10, 4, pictures) == 0 && repeats_after(PERIOD / 10, 40, pictures) == 1);
    /* When it then skips a refresh itself, the one it is behind makes up for it. */
    const int64_t last = asked;
    g_timeline_deadline_ns += 2 * PERIOD; g_timeline_present_ns += 2 * PERIOD; now = g_timeline_deadline_ns - PERIOD / 5;
    apply_present_time(NULL, 1, 0);
    assert((asked - last + PERIOD / 2) / PERIOD == 1);
    return 0;
}
'''


@unittest.skipUnless(shutil.which('cc'), 'C compiler required')
class DirectFrameTimingTest(unittest.TestCase):
    def test_only_an_unfinished_game_frame_is_left_to_the_display_queue(self):
        self.run_harness(HARNESS, 'apply_present_time')

    def test_generated_groups_keep_an_even_rhythm_when_game_frames_arrive_unevenly(self):
        self.run_harness(GROUPS, 'cadence_target', 'separate_present_target', 'group_start', 'apply_present_time')

    def run_harness(self, harness, *names):
        text = LAYER.read_text(encoding='utf-8')
        code = ''.join(function(text, name) for name in names)
        if 'group_start' in names:
            code = 'static int64_t g_group_due_ns, g_game_target_ns, g_planned_next_ns;' + chr(10) + code
        with tempfile.TemporaryDirectory() as tmp:
            source, binary = Path(tmp) / 'timing.c', Path(tmp) / 'timing'
            source.write_text(harness.replace('@CODE@', code), encoding='utf-8')
            subprocess.run(['cc', '-std=gnu11', '-Wall', '-Wextra', '-Werror', '-UNDEBUG', str(source), '-o', str(binary),
                            '-lpthread'], check=True)
            subprocess.run([str(binary)], check=True, timeout=10)


if __name__ == '__main__':
    unittest.main()
