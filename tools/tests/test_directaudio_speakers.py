import pathlib
import subprocess
import sys
import tempfile
import unittest

FOLDER = pathlib.Path('tools/directaudio').resolve()

AAUDIO = r'''
#include <stdint.h>
typedef struct { int open, xruns, size; uint32_t speakers; void *user; } AAudioStream;
typedef AAudioStream AAudioStreamBuilder;
typedef int aaudio_result_t, aaudio_stream_state_t, aaudio_performance_mode_t, aaudio_data_callback_result_t;
enum { AAUDIO_OK = 0, AAUDIO_CALLBACK_RESULT_CONTINUE = 0, AAUDIO_ERROR_UNAVAILABLE = -889, AAUDIO_ERROR_NO_MEMORY,
       AAUDIO_ERROR_INTERNAL, AAUDIO_ERROR_INVALID_FORMAT, AAUDIO_ERROR_DISCONNECTED, AAUDIO_ERROR_INVALID_STATE,
       AAUDIO_ERROR_INVALID_HANDLE, AAUDIO_ERROR_TIMEOUT };
#define AAudioStreamBuilder_setDirection(builder, direction) ((void) 0)
#define AAudioStreamBuilder_setSharingMode(builder, mode) ((void) 0)
#define AAudioStreamBuilder_setPerformanceMode(builder, mode) ((void) 0)
#define AAudioStreamBuilder_setUsage(builder, usage) ((void) 0)
#define AAudioStreamBuilder_setFormat(builder, format) ((void) 0)
#define AAudioStreamBuilder_setSampleRate(builder, rate) ((void) 0)
#define AAudioStreamBuilder_setBufferCapacityInFrames(builder, frames) ((void) 0)
#define AAudioStreamBuilder_setDataCallback(builder, callback, data) ((builder)->user = (data))
#define AAudioStreamBuilder_setErrorCallback(builder, callback, data) ((void) (callback))
#define AAudioStreamBuilder_delete(builder) ((void) 0)
#define AAudioStream_getBufferCapacityInFrames(stream) 4800
#define AAudioStream_getPerformanceMode(stream) 0
static inline void AAudioStreamBuilder_setChannelMask(AAudioStreamBuilder *b, uint32_t mask) { b->speakers = mask; }
static inline void AAudioStreamBuilder_setChannelCount(AAudioStreamBuilder *b, int32_t count) { b->speakers = 3; }
static void look(AAudioStream *s);
static inline int32_t AAudioStream_getChannelCount(AAudioStream *s) { look(s); return __builtin_popcount(s->speakers); }
static inline uint32_t AAudioStream_getChannelMask(AAudioStream *s) { return s->speakers; }
'''

HARNESS = r'''
#include <assert.h>
#include <stdbool.h>
#include <pthread.h>
#include <stdlib.h>
#include "da_speakers.h"
#include "sink/da_relay_proto.h"

#define fade(out, frames, channels, in) ((void) 0)
DEFINES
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
typedef struct { int unused; } pa_core, pa_module, pa_thread, pa_thread_mq, pa_rtpoll, pa_io_event;
typedef struct { int channels; } pa_sample_spec;
struct da_pace { int unused; };
static float rendered[960 * 8];
static int told;                      /* streams the log says are open: the app reads the output's timing from that line */
static void pa_log(const char *format, ...) { told += strstr(format, "open #") != NULL; }

STATE
static uint64_t clock_ns = 10000000000ull;
static uint64_t now_ns(void) { return clock_ns; }
static AAudioStream streams[64];
static int opens, refuse_surround, refuse_all, refusals;
static uint32_t opened;
static enum { NEVER, AT_START, AT_OPEN, AT_CLOSE, AT_COUNT, LATER } unload;
static struct userdata *current;
static AAudioStream *late_stream;     /* its last callback is still counting while the stream is replaced */
static volatile enum { NOT_YET, COUNTING, GO_ON, RETURNED } late_callback;
static int32_t late_size;             /* not zero: that callback is held as it reports this buffer size instead */
static int late_burst;                /* it is held as it asks for the burst instead, which a queue that ran dry grows by */
static int late_look;                 /* it is held right after its look at which stream plays instead */
static AAudioStream *lost_stream;     /* it does not start: its output went away */
static AAudioStream *dying_stream;    /* Android tells of its end while a stream starts, and once more while it closes */

/* Holds the reopen where it is until the unload has begun, and long enough for it to go on if it does not wait. */
static void hold(int here) {
    if (unload != here) return;
    while (!current->dead) usleep(1000);
    usleep(50000);
}

static aaudio_result_t AAudio_createStreamBuilder(AAudioStreamBuilder **out) {
    static AAudioStreamBuilder builder;

    *out = &builder;
    return AAUDIO_OK;
}
static aaudio_result_t AAudioStreamBuilder_openStream(AAudioStreamBuilder *builder, AAudioStream **out) {
    if (refuse_all || (refuse_surround && builder->speakers != DA_STEREO)) {
        refusals++;
        return AAUDIO_ERROR_UNAVAILABLE;
    }
    if (opens) hold(AT_OPEN);
    *out = &streams[opens++];
    **out = (AAudioStream) { .open = 1, .speakers = opened = builder->speakers, .user = builder->user };
    return AAUDIO_OK;
}
static void wake_reopen(struct userdata *u, const char *why);
static void request_reopen(struct userdata *u, const char *why);
static void out_error_cb(AAudioStream *aq, void *user, aaudio_result_t error);
static void AAudioStream_setBufferSizeInFrames(AAudioStream *s, int32_t frames) { assert(s->open); s->size = frames; }
static void hold_late(AAudioStream *s, int here) {
    if (s != late_stream || !here || late_callback != NOT_YET) return;
    late_callback = COUNTING;
    while (late_callback != GO_ON) usleep(1000);
}
static void look(AAudioStream *s) { hold_late(s, late_look); }
static int32_t AAudioStream_getBufferSizeInFrames(AAudioStream *s) {
    assert(s->open);
    hold_late(s, s->size == late_size);
    return s->size;
}
static int32_t AAudioStream_getFramesPerBurst(AAudioStream *s) {
    hold_late(s, late_burst);
    return 192;
}
static int32_t AAudioStream_getXRunCount(AAudioStream *s) {
    hold_late(s, !late_size && !late_burst && !late_look);
    if (unload == AT_COUNT) {  /* another stream is put in its place meanwhile */
        unload = LATER;
        request_reopen(current, "test");
        usleep(100000);
    }
    assert(s->open);
    return s->xruns;
}
static aaudio_result_t AAudioStream_requestStop(AAudioStream *s) { assert(s->open); return AAUDIO_OK; }
static aaudio_result_t AAudioStream_requestStart(AAudioStream *s) {
    assert(s->open);
    if (dying_stream) out_error_cb(dying_stream, dying_stream->user, AAUDIO_ERROR_DISCONNECTED);
    return s == lost_stream ? AAUDIO_ERROR_DISCONNECTED : AAUDIO_OK;
}
static int AAudioStream_getState(AAudioStream *s) { assert(s->open); return 0; }
static const char *AAudio_convertResultToText(aaudio_result_t res) { return ""; }
static aaudio_result_t AAudioStream_close(AAudioStream *s) {
    assert(s->open);
    if (opened != DA_STEREO) hold(AT_CLOSE);
    while (s == late_stream && late_callback != RETURNED) usleep(1000);
    if (s == dying_stream) {
        out_error_cb(s, s->user, AAUDIO_ERROR_DISCONNECTED);
        dying_stream = NULL;
    }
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
static void callback(AAudioStream *s) {
    float out[192 * 8];

    assert(out_cb(s, s->user, out, 192) == AAUDIO_CALLBACK_RESULT_CONTINUE);
}
static void *last_callback(void *stream) {
    callback(stream);
    late_callback = RETURNED;
    return NULL;
}
static void pass(struct userdata *u, uint64_t ns) {
    for (uint64_t end = clock_ns + ns; clock_ns < end; clock_ns += 2000000) follow_speakers(u);
}
static void write_speakers(const char *path, const char *text) {
    char next[600];
    FILE *file;

    snprintf(next, sizeof(next), "%s.new", path);
    file = fopen(next, "w");
    fputs(text, file);
    fclose(file);
    assert(!rename(next, path));
}
static void route(struct userdata *u, const char *text) {
    write_speakers(u->speakers_control, text);
    read_speakers(u);
    pass(u, 9000000000ull);
}
static void rest(struct userdata *u) {
    assert(!sink_set_state_in_io_thread_cb(u->sink, PA_SINK_SUSPENDED, 0) && u->suspended);
    assert(!sink_set_state_in_io_thread_cb(u->sink, PA_SINK_RUNNING, 0) && !u->suspended);
}
int main(int argc, char **argv) {
    static union { struct da_ring ring; char bytes[sizeof(struct da_ring) + 960 * 8 * sizeof(float)]; } queue = { .ring.cap_frames = 960 };
    struct da_ring *r = &queue.ring;
    pa_sink sink = { 0 };
    struct userdata state = { .ring = r, .sink = &sink, .route_speakers = 0x63f, .route_changes = 1, .speakers = 0x63f, .ss.channels = 8,
                              .frame_size = 8 * sizeof(float) }, *u = current = sink.userdata = &state;

    struct output *first;

    pthread_mutex_init(&u->lock, NULL);
    if (argv[1][0] == 'e' && argv[2][0] == 'f') dying_stream = &streams[0];
    assert(open_output(u, &first) == AAUDIO_OK && opened == DA_STEREO && !play_from(u, first));
    if (dying_stream || opens == 2) {  /* the very first stream is lost before it plays */
        assert(!dying_stream && opens == 2 && !streams[0].open && u->aq == &streams[1] && u->aq->open);
        return 0;
    }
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
    case 'r':  /* Android does not open the speakers it named, until the output changes */
        refuse_surround = u->surround = 1;
        pass(u, 9000000000ull);
        assert(reopens == 1 && opened == DA_STEREO && u->aq->open);
        rest(u);
        pass(u, 1000000000);
        u->surround = 1;
        pass(u, 9000000000ull);
        assert(reopens == 1 && u->aq->open);
        r->target_frames = 768;
        request_reopen(u, "data callback stalled");
        assert(reopens == 2 && opens == 3 && refusals == 1 && opened == DA_STEREO && r->target_frames == 768);
        reopens = 1;
        if (argv[2][0] == 'p') {
            out_error_cb(u->aq, u->aq->user, AAUDIO_ERROR_DISCONNECTED);
            assert(reopens == 2 && opened == DA_STEREO);
            refuse_surround = 0;
            out_error_cb(u->aq, u->aq->user, AAUDIO_ERROR_DISCONNECTED);
        } else {
            refuse_surround = 0;
            lost_stream = u->aq;
            rest(u);
            assert(reopens == 2 && opened == DA_STEREO);
            u->surround = 1;
            pass(u, 1000000000);
        }
        assert(reopens == 3 && opened == 0x63f && u->aq->open);
        break;
    case 'o': {  /* the sound goes to another output that renders the same speakers, and Android tells the stream nothing */
        u->speakers_control = argv[2];
        route(u, "1599 1");
        assert(!reopens);
        refuse_surround = u->surround = 1;
        for (int i = 0; i < 3; i++) {
            route(u, "1599 1");
            assert(reopens == 1 && refusals == 1 && opened == DA_STEREO && u->aq->open);
        }
        for (int i = 0; i < 3; i++) {  /* it is refused there too: asked for once, not each time Android tells of that output */
            route(u, "1599 2");
            assert(reopens == 2 && refusals == 2 && opened == DA_STEREO && u->aq->open);
        }
        refuse_surround = 0;
        route(u, "1599 3");
        assert(reopens == 3 && refusals == 2 && opened == 0x63f && u->aq->open);
        route(u, "1599 4");  /* nothing was refused: the stream plays on */
        assert(reopens == 3 && u->route_changes == 5);
        break;
    }
    case 'e':  /* Android ends a stream while another one replaces it */
        refuse_surround = u->surround = 1;
        dying_stream = argv[2][0] == 'o' ? &streams[0] : &streams[1];
        pass(u, 9000000000ull);
        assert(!dying_stream && reopens == 1 && u->aq->open);
        assert(argv[2][0] == 'o' ? opens == 2 && refusals == 1 : opens == 3 && refusals == 2);
        break;
    case 'p':  /* the stream for another layout is lost while the sink is suspended: the next one waits for the sink */
        u->suspended = 1;
        dying_stream = &streams[1];
        request_reopen(u, "test");
        assert(opens == 2 && u->aq == &streams[1]);
        dying_stream = NULL;
        assert(!sink_set_state_in_io_thread_cb(&sink, PA_SINK_RUNNING, 0) && !u->suspended);
        assert(opens == 3 && !streams[1].open && u->aq == &streams[2] && u->aq->open);
        break;
    case 't': {  /* a stream is replaced between its last callback's look at which one plays and that callback's turn */
        AAudioStream *old = u->aq;
        pthread_t thread;
        uint32_t taken;

        unload = LATER;
        late_stream = old;
        late_look = 1;
        produce(u, 960);
        assert(!(pthread_create)(&thread, NULL, last_callback, old));
        while (late_callback != COUNTING) usleep(1000);
        u->surround = 1;
        follow_speakers(u);
        while (u->aq == old) usleep(1000);
        callback(u->aq);
        taken = r->ridx;
        assert(taken == 192 && u->primed && u->remix.to == 0x63f);
        late_callback = GO_ON;
        while (u->reopen != REOPEN_IDLE) usleep(1000);
        pthread_join(thread, NULL);
        assert(r->ridx == taken && u->primed && u->remix.to == 0x63f);
        callback(u->aq);
        assert(r->ridx == taken + 192);
        break;
    }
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
    case 'x': {  /* the old stream's last callback counts underruns before or after the new stream's first one does */
        int before = atoi(argv[2]);
        AAudioStream *old = u->aq, *neu;
        pthread_t thread;

        u->adaptive = u->decay = 1;
        unload = LATER;
        callback(old);
        old->xruns = 1;
        callback(old);
        old->xruns = 5;
        late_stream = old;
        assert(!(pthread_create)(&thread, NULL, last_callback, old));
        while (late_callback != COUNTING) usleep(1000);
        u->surround = 1;
        follow_speakers(u);
        while (u->aq == old) usleep(1000);
        neu = u->aq;
        neu->xruns = 1;
        if (!before) callback(neu);
        late_callback = GO_ON;
        while (u->reopen != REOPEN_IDLE) usleep(1000);
        pthread_join(thread, NULL);
        assert(opens == 2 && !old->open && old->size == 960 && r->hw_buf_frames == neu->size);
        for (int i = 0; i < 3; i++) callback(neu);
        assert(neu->size == 768 && r->hw_buf_frames == 768);
        neu->xruns = 2;
        for (int i = 0; i < 3; i++) callback(neu);
        assert(neu->size == 960 && r->hw_buf_frames == 960);
        break;
    }
    case 'b': {  /* a stream is replaced between its last callback's look at which one plays and that callback's report */
        AAudioStream *old = u->aq;
        pthread_t thread;

        u->adaptive = 1;
        unload = LATER;
        callback(old);
        old->xruns = 1;
        late_stream = old;
        late_size = old->size + 192;
        assert(!(pthread_create)(&thread, NULL, last_callback, old));
        while (late_callback != COUNTING) usleep(1000);
        u->surround = 1;
        follow_speakers(u);
        for (int i = 0; i < 100 && u->aq == old; i++) usleep(1000);
        late_callback = GO_ON;
        while (u->reopen != REOPEN_IDLE) usleep(1000);
        pthread_join(thread, NULL);
        assert(opens == 2 && !old->open && old->size == late_size);
        assert(u->aq->size < late_size && r->hw_buf_frames == u->aq->size);
        break;
    }
    case 'd': {  /* the queue runs dry under a stream as another one with a shorter queue replaces it */
        AAudioStream *old;
        pthread_t thread;
        int32_t usual = r->target_frames;

        u->adaptive = u->surround = 1;
        pass(u, 1000000000);
        old = u->aq;
        assert(reopens == 1 && opened == 0x63f);
        callback(old);
        r->target_frames = 768;
        u->primed = 1;
        unload = LATER;
        late_stream = old;
        late_burst = 1;
        assert(!(pthread_create)(&thread, NULL, last_callback, old));
        while (late_callback != COUNTING) usleep(1000);
        u->route_speakers = DA_STEREO;
        follow_speakers(u);
        while (u->aq == old) usleep(1000);
        late_callback = GO_ON;
        while (u->reopen != REOPEN_IDLE) usleep(1000);
        pthread_join(thread, NULL);
        assert(r->underruns == 1 && opened == DA_STEREO && !old->open && u->aq->open);
        assert(usual < 768 && r->target_frames == usual);
        break;
    }
    case 'l': {  /* the queue runs dry while its lock is taken: the next callback grows it, once */
        int32_t usual = r->target_frames;

        u->adaptive = 1;
        callback(u->aq);
        u->primed = 1;
        pthread_mutex_lock(&u->lock);
        callback(u->aq);
        assert(r->underruns == 1 && r->target_frames == usual);
        pthread_mutex_unlock(&u->lock);
        produce(u, 960);
        for (int i = 0; i < 3; i++) callback(u->aq);
        assert(r->underruns == 1 && r->target_frames == usual + 192);
        break;
    }
    case 'q': {  /* the stream for another layout opens but does not start */
        int32_t usual = r->target_frames;

        u->surround = 1;
        pass(u, 1000000000);
        assert(reopens == 1 && opened == 0x63f && usual < 960);
        r->target_frames = 960;
        lost_stream = &streams[opens];
        u->route_speakers = DA_STEREO;
        pass(u, 1000000000);
        assert(reopens == 2 && !lost_stream->open && u->aq == &streams[1] && u->aq->open && r->target_frames == 960 && told == 2);
        pass(u, 2000000000);
        assert(reopens == 3 && opened == DA_STEREO && u->aq == &streams[3] && u->aq->open && r->target_frames == usual && told == 3);
        break;
    }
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
        uint32_t output;

        assert(fd >= 0 && read(fd, next, sizeof(next)) < 0);
        write_speakers(argv[2], "1599 7");
        assert(da_read_speakers(argv[2], &output) == 0x63f && output == 7);
        assert(read(fd, next, sizeof(next)) > 0);
        da_clear_watch(fd);
        assert(read(fd, next, sizeof(next)) < 0);
        remove(argv[2]);
        assert(read(fd, next, sizeof(next)) > 0 && da_read_speakers(argv[2], &output) == DA_STEREO && !output);
        write_speakers(argv[2], "63");  /* from an app that gives no number */
        assert(da_read_speakers(argv[2], &output) == 0x3f && !output);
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
                  cut('static uint32_t wanted_speakers(', 'static int leave_mmap(') +
                  cut('static void close_output(', 'static void speakers_written(') +
                  cut('static void follow_speakers(', 'static void channel_map(') +
                  cut('static void produce(', 'static int sink_process_msg(') +
                  cut('static int sink_set_state_in_io_thread_cb(', 'static void thread_func('))
        cls.dir = tempfile.TemporaryDirectory()
        path = pathlib.Path(cls.dir.name)
        (path / 'aaudio').mkdir()
        (path / 'aaudio/AAudio.h').write_text(AAUDIO)
        state = cut('enum { REOPEN_IDLE', '#include "../../aaudio-sink/android-volume.h"')
        defines = '\n'.join(line for line in sink.splitlines() if line.startswith('#define DA_'))
        (path / 'speakers.c').write_text(HARNESS.replace('DEFINES', defines).replace('STATE\n', state).replace('SOURCE', source))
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

    def test_refused_surround_folds_to_stereo_once_until_the_output_changes(self):
        for change in ('playing', 'suspended'):
            with self.subTest(change):
                self.check('refused', change)

    def test_refused_surround_is_asked_for_once_on_another_output_with_the_same_speakers(self):
        self.check('output', str(pathlib.Path(self.dir.name, 'route')))

    def test_an_error_concerns_only_the_stream_it_came_from(self):
        for stream in ('old', 'new', 'first'):
            with self.subTest(stream):
                self.check('error', stream)

    def test_an_unload_during_a_reopen_ends_and_leaves_nothing_running(self):
        for moment, at in (('before it starts', 1), ('while a stream opens', 2), ('while the old stream closes', 3)):
            with self.subTest(moment):
                self.check('unload', str(at))

    def test_a_new_streams_underruns_grow_its_buffer_once_each_whatever_the_old_one_counts(self):
        for order, before in (('the old stream counts first', 1), ('the new stream counts first', 0)):
            with self.subTest(order):
                self.check('xruns', str(before))

    def test_a_replaced_stream_takes_nothing_from_the_queue_once_the_new_one_played(self):
        self.check('take')

    def test_a_stream_lost_while_the_sink_is_suspended_is_replaced_when_it_resumes(self):
        self.check('paused')

    def test_a_replaced_stream_does_not_report_its_buffer_for_the_new_one(self):
        self.check('buffer')

    def test_a_replaced_stream_that_runs_dry_does_not_grow_the_new_ones_queue(self):
        self.check('dry')

    def test_a_queue_that_runs_dry_while_its_lock_is_taken_grows_with_the_next_callback(self):
        self.check('locked')

    def test_a_stream_that_does_not_start_changes_neither_the_queue_nor_the_timing_in_the_log(self):
        self.check('queue')

    def test_the_log_does_not_read_a_stream_that_is_replaced(self):
        self.check('count')

    def test_a_suspended_sink_resumes_in_stereo(self):
        self.check('suspend')

    def test_the_watch_tells_of_every_new_speakers_file(self):
        self.check('watch', str(pathlib.Path(self.dir.name, 'speakers')))


RELAY = r'''
#include <assert.h>
#include <pthread.h>
#include <stdlib.h>
#include "da_speakers.h"

#define REVENT(...) ((void) 0)
enum { REOPEN_IDLE };
struct output { int unused; };
struct client {
    struct client *next;
    AAudioStream *aq;
    int pid, dead, surround, reopen;
    uint32_t asked, refused_at;
    uint64_t layout_retry_ns;
};
static pthread_mutex_t g_clients_lock = PTHREAD_MUTEX_INITIALIZER;
static struct client *g_clients;
static uint64_t clock_ns = 10000000000ull;
static uint64_t now_ns(void) { return clock_ns; }
static void look(AAudioStream *s) { }
static int reopens, refusals, refuse_surround;
static aaudio_result_t open_speakers(struct client *c, uint32_t speakers, struct output **out) {
    if (!refuse_surround || speakers == DA_STEREO) return AAUDIO_OK;
    refusals++;
    return AAUDIO_ERROR_UNAVAILABLE;
}
static aaudio_result_t open_output(struct client *c, struct output **out);
static void request_reopen(struct client *c, const char *why) {
    struct output *neu;

    reopens++;
    assert(open_output(c, &neu) == AAUDIO_OK);
}

SOURCE
static void route(const char *text) {
    FILE *file = fopen(g_speakers_control, "w");

    fputs(text, file);
    fclose(file);
    speakers_control_update();
    for (int i = 0; i < 90; i++, clock_ns += 100000000) follow_speakers();
}
int main(int argc, char **argv) {
    AAudioStream stream = { 0 };
    struct client stereo = { .aq = &stream, .asked = DA_STEREO }, game = { .next = &stereo, .aq = &stream, .asked = DA_STEREO, .surround = 1 };

    g_speakers_control = argv[1];
    g_clients = &game;
    refuse_surround = 1;
    for (int i = 0; i < 3; i++) {
        route("1599 1");
        assert(reopens == 1 && refusals == 1 && game.asked == DA_STEREO);
    }
    for (int i = 0; i < 3; i++) {  /* another output with the same speakers, which refuses them too */
        route("1599 2");
        assert(reopens == 2 && refusals == 2 && game.asked == DA_STEREO);
    }
    refuse_surround = 0;
    route("1599 3");
    assert(reopens == 3 && refusals == 2 && game.asked == 0x63f);
    route("1599 4");  /* nothing was refused: the stream plays on */
    assert(reopens == 3 && g_route_changes == 5 && stereo.asked == DA_STEREO);
    return 0;
}
'''


@unittest.skipUnless(sys.platform == 'linux', 'inotify')
class DirectAudioRelaySpeakersTest(unittest.TestCase):
    def test_refused_surround_is_asked_for_once_on_another_output_with_the_same_speakers(self):
        # The relay's source is fetched for a build only; these functions are whole in the patch.
        patched = '\n'.join(line[1:] for line in (FOLDER / 'surround.patch').read_text().splitlines()
                            if line.startswith(('+', ' ')))

        def function(start):
            at = patched.index(start)
            return patched[at:patched.index('\n}\n', at) + 3]
        route = [line for line in patched.splitlines() if line.startswith(('static const char *g_speakers', 'static uint32_t g_'))]
        source = '\n'.join(route + list(map(function, (
            'static uint32_t wanted_speakers(', 'static aaudio_result_t open_output(',
            'static void speakers_control_update(', 'static void follow_speakers('))))
        with tempfile.TemporaryDirectory() as folder:
            path = pathlib.Path(folder)
            (path / 'aaudio').mkdir()
            (path / 'aaudio/AAudio.h').write_text(AAUDIO)
            (path / 'relay.c').write_text(RELAY.replace('SOURCE', source))
            subprocess.run(['cc', '-O1', '-Werror', '-D_GNU_SOURCE', '-D__builtin_available(...)=1', f'-I{path}', f'-I{FOLDER}',
                            str(path / 'relay.c'), '-o', str(path / 'relay'), '-pthread', '-lm'], check=True)
            subprocess.run([str(path / 'relay'), str(path / 'speakers')], check=True, timeout=10)


if __name__ == '__main__':
    unittest.main()
