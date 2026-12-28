import pathlib
import subprocess
import sys
import tempfile
import unittest

FOLDER = pathlib.Path('tools/directaudio').resolve()

AAUDIO = r'''
#include <stdint.h>
typedef struct { int open, xruns; } AAudioStream;
typedef struct AAudioStreamBuilder AAudioStreamBuilder;
typedef int aaudio_result_t, aaudio_stream_state_t;
enum { AAUDIO_OK = 0, AAUDIO_ERROR_UNAVAILABLE = -889 };
static inline void AAudioStreamBuilder_setChannelMask(AAudioStreamBuilder *b, uint32_t mask) {}
static inline void AAudioStreamBuilder_setChannelCount(AAudioStreamBuilder *b, int32_t count) {}
static inline int32_t AAudioStream_getChannelCount(AAudioStream *s) { return 2; }
static inline uint32_t AAudioStream_getChannelMask(AAudioStream *s) { return 3; }
'''

HARNESS = r'''
#include <assert.h>
#include <stdbool.h>
#include <pthread.h>
#include <stdlib.h>
#include "da_speakers.h"
#include "sink/da_relay_proto.h"

#define pa_log(...) ((void) 0)
#define PA_MIN(a, b) ((a) < (b) ? (a) : (b))
typedef enum { PA_SINK_RUNNING, PA_SINK_SUSPENDED } pa_sink_state_t;
typedef int pa_suspend_cause_t;
typedef uint64_t pa_usec_t;
typedef struct { struct userdata *userdata; struct { pa_sink_state_t state; int rewind_requested; } thread_info; } pa_sink;
typedef struct { float *memblock; } pa_memchunk;
#define PA_SINK_IS_OPENED(state) ((state) == PA_SINK_RUNNING)
#define pa_rtpoll_set_timer_disabled(poll) ((void) 0)
#define pa_rtpoll_set_timer_relative(poll, usec) ((void) 0)
#define pa_sink_process_rewind(sink, bytes) ((void) 0)
#define pa_sink_render_full(sink, bytes, chunk) ((chunk)->memblock = rendered)
#define pa_memblock_acquire_chunk(chunk) ((const uint8_t *) (chunk)->memblock)
#define pa_memblock_release(block) ((void) 0)
#define pa_memblock_unref(block) ((void) 0)
#define pa_rtclock_now() 1
#define pa_sink_set_max_request_within_thread(sink, bytes) ((void) 0)
#define pa_sink_set_fixed_latency_within_thread(sink, usec) ((void) 0)
#define frames_to_usec(u, frames) 0
#define watchdog(u) ((void) 0)
#define STATS_EVERY_USEC 1
#define WATCHDOG_TICK_USEC 1
static float rendered[480 * 8];

struct userdata {
    AAudioStream *aq;
    struct da_ring *ring;
    pa_sink *sink;
    struct { int channels; } ss;
    size_t frame_size;
    uint32_t speakers;
    struct da_remix remix;
    bool limiter;
    pthread_mutex_t lock;
    int32_t last_xrun;
    uint64_t last_cb_ns, wd_last_tick_ns;
    int reopen, suspended, primed;
    int32_t burst, seen_target, seen_hw_buf;
    uint32_t seen_underruns;
    pa_usec_t settled_at, stats_at, next_watchdog;
    volatile int dead;
    void *rtpoll;
    uint32_t route_speakers, asked_speakers;
    uint64_t layout_retry_ns;
    int surround;
};
static uint64_t clock_ns = 10000000000ull;
static uint64_t now_ns(void) { return clock_ns; }
static AAudioStream streams[64];
static int opens, refuse_surround, refuse_all;
static uint32_t opened;
static enum { NEVER, AT_START, AT_OPEN, AT_CLOSE, AT_COUNT, LATER } unload;
static int late_xruns = -1, new_xruns;
static struct userdata *current;

enum { REOPEN_IDLE, REOPEN_WORKING, REOPEN_AGAIN };

/* Holds the reopen where it is until the unload has begun, and long enough for it to go on if it does not wait. */
static void hold(int here) {
    if (unload != here) return;
    while (!current->dead) usleep(1000);
    usleep(50000);
}

static aaudio_result_t open_speakers(struct userdata *u, uint32_t speakers, AAudioStream **out) {
    if (refuse_all || (refuse_surround && speakers != DA_STEREO)) return AAUDIO_ERROR_UNAVAILABLE;
    if (opens) hold(AT_OPEN);
    *out = &streams[opens++];
    (*out)->open = 1;
    opened = speakers;
    return AAUDIO_OK;
}
static void request_reopen(struct userdata *u, const char *why);
static int32_t AAudioStream_getBufferSizeInFrames(AAudioStream *s) { assert(s->open); return 576; }
static int32_t AAudioStream_getXRunCount(AAudioStream *s) {
    if (unload == AT_COUNT) {  /* another stream is put in its place meanwhile */
        unload = LATER;
        request_reopen(current, "test");
        usleep(100000);
    }
    assert(s->open);
    return s->xruns;
}
static aaudio_result_t AAudioStream_requestStop(AAudioStream *s) { assert(s->open); return AAUDIO_OK; }
static aaudio_result_t AAudioStream_requestStart(AAudioStream *s) { assert(s->open); return AAUDIO_OK; }
static int AAudioStream_getState(AAudioStream *s) { assert(s->open); return 0; }
static const char *AAudio_convertResultToText(aaudio_result_t res) { return ""; }
static aaudio_result_t AAudioStream_close(AAudioStream *s) {
    assert(s->open);
    if (opened != DA_STEREO) hold(AT_CLOSE);
    if (late_xruns >= 0) current->last_xrun = late_xruns;
    if (current->aq) current->aq->xruns = new_xruns;
    s->open = 0;
    return AAUDIO_OK;
}
static int reopens;
static void *(*worker)(void *);
static void *late(void *user) { hold(AT_START); return worker(user); }
static int start(pthread_t *thread, void *(*run)(void *), void *user) {
    reopens++;
    worker = run;
    if (unload) return pthread_create(thread, NULL, late, user);
    run(user);
    return 0;
}
static int leave(pthread_t thread) { return unload ? pthread_detach(thread) : 0; }
#define pthread_create(thread, attr, run, user) start(thread, run, user)
#define pthread_detach leave

SOURCE
static void pass(struct userdata *u, uint64_t ns) {
    for (uint64_t end = clock_ns + ns; clock_ns < end; clock_ns += 2000000) follow_speakers(u);
}
int main(int argc, char **argv) {
    static union { struct da_ring ring; char bytes[sizeof(struct da_ring) + 960 * 8 * sizeof(float)]; } queue = { .ring.cap_frames = 960 };
    struct da_ring *r = &queue.ring;
    pa_sink sink = { 0 };
    struct userdata state = { .ring = r, .sink = &sink, .route_speakers = 0x63f, .speakers = 0x63f, .ss.channels = 8,
                              .frame_size = 8 * sizeof(float) }, *u = current = sink.userdata = &state;

    pthread_mutex_init(&u->lock, NULL);
    assert(open_output(u, &u->aq) == AAUDIO_OK && opened == DA_STEREO);
    pass(u, 1000000000);
    assert(reopens == 0);
    switch (argv[1][0]) {
    case 'f':  /* the output turns stereo while Android opens nothing at all */
        u->surround = 1;
        pass(u, 1000000000);
        assert(reopens == 1 && opened == 0x63f);
        refuse_all = 1;
        u->route_speakers = DA_STEREO;
        pass(u, 9000000000ull);
        assert(reopens == 6 && opened == 0x63f && u->aq->open);
        refuse_all = 0;
        pass(u, 9000000000ull);
        assert(reopens == 7 && opened == DA_STEREO && u->aq->open);
        break;
    case 'r':  /* Android does not open the speakers it named */
        refuse_surround = u->surround = 1;
        pass(u, 9000000000ull);
        assert(reopens == 1 && opened == DA_STEREO && u->aq->open);
        break;
    case 'u': {  /* the sink is unloaded while it reopens: at the start, while a stream opens, while the old one closes */
        struct userdata gone;

        unload = atoi(argv[2]);
        u->surround = 1;
        follow_speakers(u);
        assert(reopens == 1);
        if (unload != AT_START) while (opens < 2 && !(unload == AT_OPEN && u->reopen == REOPEN_WORKING)) usleep(1000);
        close_output(u);
        memset(u, 0x5a, sizeof(*u));  /* freed */
        gone = *u;
        usleep(200000);
        assert(!memcmp(u, &gone, sizeof(gone)));
        for (int i = 0; i < opens; i++) assert(!streams[i].open);
        break;
    }
    case 'x':  /* the old stream's last callback counted its own underruns, or the new stream already has one */
        late_xruns = atoi(argv[2]);
        new_xruns = atoi(argv[3]);
        u->surround = 1;
        pass(u, 1000000000);
        assert(reopens == 1 && u->last_xrun == 0);
        break;
    case 'c':  /* a stream is replaced while its underruns are read for the log */
        unload = AT_COUNT;
        u->settled_at = 1;
        service_ring(u);
        assert(!u->settled_at && reopens == 1);
        while (u->reopen != REOPEN_IDLE) usleep(1000);
        assert(opens == 2 && !streams[0].open && streams[1].open);
        break;
    case 's': {  /* what was queued before a suspend is played around it, and the rest is stereo */
        float out[480 * 8];

        for (int i = 0; i < 480; i++) rendered[i * 8 + 4] = 0.1f;
        produce(u, 480);
        pass(u, 1000000000);
        assert(reopens == 1 && opened == 0x63f);
        da_remix_init(&u->remix, u->speakers, opened);
        assert(!sink_set_state_in_io_thread_cb(&sink, PA_SINK_SUSPENDED, 0) && u->suspended);
        play(u, 0, out, 240);
        assert(!sink_set_state_in_io_thread_cb(&sink, PA_SINK_RUNNING, 0) && !u->suspended);
        play(u, 240, out, 240);
        assert(out[4] == 0.1f);
        for (int i = 0; i < 480; i++) rendered[i * 8] = 0.1f, rendered[i * 8 + 4] = 0;
        produce(u, 480);
        pass(u, 1000000000);
        assert(reopens == 2 && opened == DA_STEREO && u->aq->open);
        break;
    }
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
        source = (cut('static void play(', '/* Most of what') +
                  cut('static uint32_t wanted_speakers(', 'static void record_callback(') +
                  cut('static aaudio_result_t open_output(', 'static int leave_mmap(') +
                  cut('static void close_output(', 'static void read_speakers(') +
                  cut('static void follow_speakers(', 'static void channel_map(') +
                  cut('static void produce(', 'static int sink_process_msg(') +
                  cut('static int sink_set_state_in_io_thread_cb(', 'static void thread_func('))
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

    def test_an_unload_during_a_reopen_ends_and_leaves_nothing_running(self):
        for moment, at in (('before it starts', 1), ('while a stream opens', 2), ('while the old stream closes', 3)):
            with self.subTest(moment):
                self.check('unload', str(at))

    def test_a_reopen_forgets_the_old_streams_underruns_and_none_of_the_new(self):
        self.check('xruns', '5', '0')
        self.check('xruns', '0', '1')

    def test_the_log_does_not_read_a_stream_that_is_replaced(self):
        self.check('count')

    def test_a_suspended_sink_resumes_in_stereo(self):
        self.check('suspend')

    def test_the_watch_tells_of_every_new_speakers_file(self):
        self.check('watch', str(pathlib.Path(self.dir.name, 'speakers')))


if __name__ == '__main__':
    unittest.main()
