import pathlib
import subprocess
import sys
import tempfile
import unittest

FOLDER = pathlib.Path('tools/directaudio').resolve()

AAUDIO = r'''
#include <stdint.h>
typedef struct { int open, reads; } AAudioStream;
typedef struct AAudioStreamBuilder AAudioStreamBuilder;
typedef int aaudio_result_t;
enum { AAUDIO_OK = 0, AAUDIO_ERROR_UNAVAILABLE = -889 };
static inline void AAudioStreamBuilder_setChannelMask(AAudioStreamBuilder *b, uint32_t mask) {}
static inline void AAudioStreamBuilder_setChannelCount(AAudioStreamBuilder *b, int32_t count) {}
static inline int32_t AAudioStream_getChannelCount(AAudioStream *s) { return 2; }
static inline uint32_t AAudioStream_getChannelMask(AAudioStream *s) { return 3; }
'''

HARNESS = r'''
#include <assert.h>
#include <pthread.h>
#include <stdlib.h>
#include "da_speakers.h"

#define pa_log(...) ((void) 0)
struct ring { int32_t hw_buf_frames; };
struct userdata {
    AAudioStream *aq;
    struct ring *ring;
    pthread_mutex_t lock;
    int32_t last_xrun;
    int reopen_running, reopen_redo, suspended;
    volatile int dead;
    uint32_t route_speakers, asked_speakers;
    uint64_t layout_retry_ns;
    int surround;
};
static uint64_t clock_ns = 10000000000ull;
static uint64_t now_ns(void) { return clock_ns; }
static AAudioStream streams[64];
static int opens, refuse_surround, refuse_all, unload;
static uint32_t opened;

static aaudio_result_t open_speakers(struct userdata *u, uint32_t speakers, AAudioStream **out) {
    if (refuse_all || (refuse_surround && speakers != DA_STEREO)) return AAUDIO_ERROR_UNAVAILABLE;
    *out = &streams[opens++];
    (*out)->open = 1;
    opened = speakers;
    return AAUDIO_OK;
}
static int32_t used(AAudioStream *s) { assert(s && s->open); return ++s->reads; }
#define AAudioStream_getXRunCount used
#define AAudioStream_getBufferSizeInFrames used
static aaudio_result_t AAudioStream_requestStop(AAudioStream *s) { assert(s->open); return AAUDIO_OK; }
static struct userdata *current;
static aaudio_result_t AAudioStream_close(AAudioStream *s) {
    assert(s->open);
    s->open = 0;
    if (unload) {
        AAudioStream *aq;
        unload = 0;
        current->dead = 1;
        pthread_mutex_lock(&current->lock);
        aq = current->aq;
        current->aq = NULL;
        pthread_mutex_unlock(&current->lock);
        aq->open = 0;
    }
    return AAUDIO_OK;
}
static int reopens;
static void request_reopen(struct userdata *u, const char *why);
SOURCE
static void request_reopen(struct userdata *u, const char *why) {
    reopens++;
    u->reopen_running = 1;
    reopen_thread(u);
    assert(!u->reopen_running);
}
static void play(struct userdata *u, uint64_t ns) {
    for (uint64_t end = clock_ns + ns; clock_ns < end; clock_ns += 2000000) follow_speakers(u);
}
int main(int argc, char **argv) {
    struct ring ring = { 0 };
    struct userdata state = { .ring = &ring, .route_speakers = 0x63f }, *u = current = &state;

    pthread_mutex_init(&u->lock, NULL);
    assert(open_output(u, &u->aq) == AAUDIO_OK && opened == DA_STEREO);
    play(u, 1000000000);
    assert(reopens == 0);
    switch (argv[1][0]) {
    case 'f':  /* the output turns stereo while Android opens nothing at all */
        u->surround = 1;
        play(u, 1000000000);
        assert(reopens == 1 && opened == 0x63f);
        refuse_all = 1;
        u->route_speakers = DA_STEREO;
        play(u, 9000000000ull);
        assert(reopens == 6 && opened == 0x63f && u->aq->open);
        refuse_all = 0;
        play(u, 9000000000ull);
        assert(reopens == 7 && opened == DA_STEREO && u->aq->open);
        break;
    case 'r':  /* Android does not open the speakers it named */
        refuse_surround = u->surround = 1;
        play(u, 9000000000ull);
        assert(reopens == 1 && opened == DA_STEREO && u->aq->open);
        break;
    case 'u':  /* the sink is unloaded while the old stream closes */
        unload = u->surround = 1;
        play(u, 1000000000);
        assert(reopens == 1 && !u->aq && opens == 2 && streams[1].reads == 0);
        break;
    case 'w': {
        char next[600];
        int fd = da_watch_speakers(argv[2]), again;
        FILE *file;

        assert(fd >= 0 && read(fd, next, sizeof(next)) < 0);
        snprintf(next, sizeof(next), "%s.new", argv[2]);
        file = fopen(next, "w");
        fputs("1599", file);
        fclose(file);
        assert(!rename(next, argv[2]) && da_read_speakers(argv[2]) == 0x63f);
        assert(read(fd, next, sizeof(next)) > 0);
        da_clear_watch(fd);
        assert(read(fd, next, sizeof(next)) < 0);
        remove(argv[2]);
        assert(read(fd, next, sizeof(next)) > 0 && da_read_speakers(argv[2]) == DA_STEREO);
        again = da_watch_speakers(NULL);
        assert(again == -1 && da_watch_speakers("speakers") == -1 && da_watch_speakers("/nowhere/at/all/speakers") == -1);
        break;
    }
    }
    return 0;
}
'''


@unittest.skipUnless(sys.platform == 'linux', 'inotify')
class DirectAudioSpeakersTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        sink = (FOLDER / 'sink/module-directaudio-native-sink.c').read_text()

        def cut(start, end):
            return sink[sink.index(start):sink.index(end)]
        source = (cut('static uint32_t wanted_speakers(', 'static void record_callback(') +
                  cut('static aaudio_result_t open_output(', 'static void request_reopen(struct userdata *u, const char *why) {') +
                  cut('static void follow_speakers(', 'static void channel_map('))
        cls.dir = tempfile.TemporaryDirectory()
        path = pathlib.Path(cls.dir.name)
        (path / 'aaudio').mkdir()
        (path / 'aaudio/AAudio.h').write_text(AAUDIO)
        (path / 'speakers.c').write_text(HARNESS.replace('SOURCE', source))
        cls.binary = str(path / 'follow')
        subprocess.run(['cc', '-O1', '-Werror', '-D_GNU_SOURCE', '-D__builtin_available(...)=1', f'-I{path}', f'-I{FOLDER}',
                        str(path / 'speakers.c'), '-o', cls.binary, '-pthread', '-lm'], check=True)

    @classmethod
    def tearDownClass(cls):
        cls.dir.cleanup()

    def check(self, *args):
        subprocess.run([self.binary, *args], check=True, timeout=10)

    def test_speakers_that_would_not_open_are_asked_for_again_every_two_seconds(self):
        self.check('failed')

    def test_refused_surround_folds_to_stereo_once(self):
        self.check('refused')

    def test_an_unload_during_a_reopen_leaves_the_closed_stream_alone(self):
        self.check('unload')

    def test_the_watch_tells_of_every_new_speakers_file(self):
        self.check('watch', str(pathlib.Path(self.dir.name, 'speakers')))


if __name__ == '__main__':
    unittest.main()
