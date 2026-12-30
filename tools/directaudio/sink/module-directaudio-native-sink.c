/*
 * Derived from the AAudio engine of DirectAudio's relay helper (directaudio-relay.c) by The412Banner.
 *
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
#ifdef HAVE_CONFIG_H
#include <config.h>
#endif

#include <errno.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <sys/resource.h>
#include <sys/syscall.h>
#include <time.h>
#include <unistd.h>

#include <aaudio/AAudio.h>

#include <pulse/rtclock.h>
#include <pulse/timeval.h>
#include <pulse/util.h>
#include <pulse/xmalloc.h>

#include <pulsecore/core-util.h>
#include <pulsecore/log.h>
#include <pulsecore/macro.h>
#include <pulsecore/modargs.h>
#include <pulsecore/module.h>
#include <pulsecore/rtpoll.h>
#include <pulsecore/sink.h>
#include <pulsecore/thread-mq.h>
#include <pulsecore/thread.h>

#include "../da_layout.h"
#include "../da_output_path.h"
#include "../da_speakers.h"
#include "da_relay_proto.h"

PA_MODULE_AUTHOR("The412Banner");
PA_MODULE_DESCRIPTION("Android audio output: DirectAudio's AAudio engine, in-process");
PA_MODULE_VERSION(PACKAGE_VERSION);
PA_MODULE_LOAD_ONCE(false);
PA_MODULE_USAGE(
        "control_dir=<Android media volume bridge directory> "
        "sink_name=<name for the sink> "
        "sink_properties=<properties for the sink> "
        "speakers=<speaker mask the sink offers, decimal; 3 = stereo> "
        "speakers_control=<file with the speaker mask Android renders on the current route> "
        "volume=<initial volume, linear, 1.0 = full> "
        "performance_mode=<0 none, 1 low latency, 2 power saving> "
        "buffer_ms=<device buffer to start with, ms; rounded up to whole bursts, never below two> "
        "max_ms=<largest the device buffer may grow to, ms> "
        "ring_ms=<queue kept ahead of the device, ms; never below two bursts> "
        "adaptive=<grow the buffers after underruns: 0 or 1> "
        "decay=<shrink the device buffer again after a quiet spell: 0 or 1> "
        "limiter=<soft-knee limiter on the way out: 0 or 1> "
        "watchdog=<rebuild the stream when its callback stalls: 0 or 1>");

#define DEFAULT_SINK_NAME "DirectAudio"
#define STATS_EVERY_USEC (30 * PA_USEC_PER_SEC)
#define WATCHDOG_TICK_USEC (1 * PA_USEC_PER_SEC)
#define AUDIO_NICE (-16)

#define DA_DEFAULT_MS         12
#define DA_DEFAULT_MAX_MS     100
#define DA_DEFAULT_RING_MS    12
#define DA_RING_CAP_MS_LOCAL  250
#define DA_FREEZE_GAP_NS      500000000ull
#define DA_CB_STALL_NS        1000000000ull
#define DA_HOST_RESTART_STALLS 3
#define DA_DECAY_QUIET_NS     10000000000ull
#define DA_DECAY_PUNISH_NS    5000000000ull
#define DA_DECAY_MAX_BACKOFF  32
#define DA_MIN_BUFFER_BURSTS  2
#define DA_FADE_FRAMES        64

static const char* const valid_modargs[] = {
    "control_dir",
    "sink_name", "sink_properties", "volume", "performance_mode", "buffer_ms", "max_ms", "ring_ms",
    "adaptive", "decay", "limiter", "watchdog", "speakers", "speakers_control", NULL
};

struct android_volume;

enum { REOPEN_IDLE, REOPEN_WORKING, REOPEN_AGAIN };

/* One stream and how its buffer adapts. During a reopen two of them have callbacks. */
struct output {
    struct userdata *u;
    AAudioStream *aq;
    int32_t last_xrun, base_buf_frames, decay_floor;
    uint64_t last_xrun_ns, last_decay_ns;
    unsigned int decay_backoff;
    int32_t burst, ring_floor;    /* what the queue is to be once this one plays */
    int other_layout, ran_dry;
    int lost;                     /* Android ended it, most often since the output changed */
};

struct userdata {
    struct android_volume *android_volume;
    pa_core *core;
    pa_module *module;
    pa_sink *sink;

    pa_thread *thread;
    pa_thread_mq thread_mq;
    pa_rtpoll *rtpoll;

    pa_sample_spec ss;
    size_t frame_size;

    aaudio_performance_mode_t perf;
    int32_t target_ms, max_ms, ring_ms;
    bool adaptive, decay, limiter, watchdog_on;

    struct da_ring *ring;
    int32_t burst;
    int32_t ring_max_target;

    AAudioStream *aq;
    struct output outputs[2], *playing;
    pthread_mutex_t lock;
    uint64_t last_cb_ns, wd_last_tick_ns;
    unsigned int cb_count, wd_last_cb;
    uint64_t stall_state, cb_seen_ns, cb_streak_ns;
    uint32_t cb_frames;
    struct da_pace pace;
    int reopen, reopen_asked;
    int consuming, primed, starved;
    int suspended;
    volatile int dead;

    uint32_t speakers;
    struct da_remix remix;
    uint32_t route_speakers, asked_speakers;
    uint32_t route_changes, refused_at;     /* the change after which Android refused the route's speakers */
    uint64_t layout_retry_ns;
    int surround;
    char *speakers_control;
    uint32_t route_output;                  /* the app's number for it */
    int speakers_watch;
    pa_io_event *speakers_event;

    int32_t seen_target, seen_hw_buf;
    uint32_t seen_underruns;
    pa_usec_t next_watchdog, settled_at, stats_at;
    unsigned int opens;
};

#include "../../aaudio-sink/android-volume.h"


static uint64_t now_ns(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t) ts.tv_sec * 1000000000ull + (uint64_t) ts.tv_nsec;
}

static void wake_reopen(struct userdata *u, const char *why);

static void fade(float *p, uint32_t frames, uint32_t channels, int in) {
    uint32_t i, ch;

    for (i = 0; i < frames; i++) {
        float g = (float) (in ? i + 1 : frames - i) / (float) (frames + 1);

        for (ch = 0; ch < channels; ch++)
            p[(size_t) i * channels + ch] *= g;
    }
}

static void play(struct userdata *u, uint32_t slot, float *out, uint32_t frames) {
    const float *in = &u->ring->data[(size_t) slot * u->remix.from_channels];
    size_t samples = (size_t) frames * u->remix.to_channels;

    if (u->remix.from == u->remix.to)
        memcpy(out, in, samples * sizeof(float));
    else {
        memset(out, 0, samples * sizeof(float));
        da_remix_add(&u->remix, in, out, frames);
    }
    if (u->limiter)
        da_limit(out, (uint32_t) samples);
}

/* Most of what a surround sink is given is still stereo, and Android has its low-latency output only for that:
 * the stream takes the route's speakers once something plays that stereo cannot place, unless this output refused them. */
static uint32_t wanted_speakers(struct userdata *u) {
    if (!__atomic_load_n(&u->surround, __ATOMIC_ACQUIRE) ||
        __atomic_load_n(&u->refused_at, __ATOMIC_SEQ_CST) == __atomic_load_n(&u->route_changes, __ATOMIC_SEQ_CST))
        return DA_STEREO;
    return __atomic_load_n(&u->route_speakers, __ATOMIC_ACQUIRE);
}

static void record_callback(struct userdata *u) {
    uint64_t now = now_ns(), state;
    int playing;

    if (!u->cb_seen_ns || now - u->cb_seen_ns > DA_FREEZE_GAP_NS) u->cb_streak_ns = now;
    u->cb_seen_ns = now;
    playing = now - u->cb_streak_ns >= DA_CB_STALL_NS;

    state = __atomic_load_n(&u->stall_state, __ATOMIC_SEQ_CST);
    while (!__atomic_compare_exchange_n(&u->stall_state, &state,
            (((state >> 32) + 1) << 32) | (playing ? 0 : (uint32_t) state), 0, __ATOMIC_SEQ_CST, __ATOMIC_SEQ_CST)) {}
}

static aaudio_data_callback_result_t out_cb(AAudioStream *aq, void *user, void *audioData, int32_t numFrames) {
    struct output *o = user;
    struct userdata *u = o->u;
    struct da_ring *r = u->ring;
    float *out = audioData;
    AAudioStream *live = __atomic_load_n(&u->aq, __ATOMIC_SEQ_CST);
    uint32_t cap = r->cap_frames;
    uint32_t frames = (uint32_t) numFrames;
    uint32_t speakers = da_speakers_of(aq), channels = (uint32_t) da_channels(speakers);
    uint32_t ridx, avail, n = 0;
    int fade_in = 0, short_read = 0, starving = 0;
    int playing = !live || aq == live;
    uint64_t now;

    if (playing) playing = !__atomic_exchange_n(&u->consuming, 1, __ATOMIC_SEQ_CST);
    /* Another stream may have replaced this one since, and played: what is queued is that one's. */
    if (playing && (live = __atomic_load_n(&u->aq, __ATOMIC_SEQ_CST)) && aq != live) {
        __atomic_store_n(&u->consuming, 0, __ATOMIC_RELEASE);
        playing = 0;
    }
    if (!playing) {
        memset(out, 0, (size_t) frames * channels * sizeof(float));
        return AAUDIO_CALLBACK_RESULT_CONTINUE;
    }
    if (u->remix.to != speakers) {
        da_remix_init(&u->remix, u->speakers, speakers);
        u->primed = u->starved = 0;     /* the queue still has the last stream's depth */
    }

    record_callback(u);
    __atomic_add_fetch(&u->cb_frames, frames, __ATOMIC_RELAXED);

    ridx = __atomic_load_n(&r->ridx, __ATOMIC_ACQUIRE);
    avail = __atomic_load_n(&r->widx, __ATOMIC_ACQUIRE) - ridx;
    if (!u->primed) {
        uint32_t start = (uint32_t) __atomic_load_n(&r->target_frames, __ATOMIC_ACQUIRE);

        if (start < frames) start = frames;
        if (start > cap) start = cap;
        u->primed = fade_in = avail >= start;
        if (u->primed) u->starved = 0;
        else starving = u->starved;
    }
    if (u->primed) {
        uint32_t slot = ridx % cap, first;

        n = frames < avail ? frames : avail;
        first = cap - slot < n ? cap - slot : n;
        play(u, slot, out, first);
        if (n > first)
            play(u, 0, out + (size_t) first * channels, n - first);
        if (fade_in)
            fade(out, n < DA_FADE_FRAMES ? n : DA_FADE_FRAMES, channels, 1);
        if (n < frames) {
            uint32_t tail = n < DA_FADE_FRAMES ? n : DA_FADE_FRAMES;

            fade(out + (size_t) (n - tail) * channels, tail, channels, 0);
            u->primed = 0;
            u->starved = 1;
            short_read = 1;
        }
        __atomic_store_n(&r->ridx, ridx + n, __ATOMIC_RELEASE);
    }
    memset(out + (size_t) n * channels, 0, (size_t) (frames - n) * channels * sizeof(float));
    __atomic_store_n(&u->consuming, 0, __ATOMIC_RELEASE);

    now = now_ns();
    {
        uint64_t prev = __atomic_exchange_n(&u->last_cb_ns, now, __ATOMIC_SEQ_CST);

        if (prev && now - prev > DA_FREEZE_GAP_NS) {
            o->last_xrun = AAudioStream_getXRunCount(aq);
            o->last_xrun_ns = now;
        }
    }
    __atomic_add_fetch(&u->cb_count, 1, __ATOMIC_SEQ_CST);
    __atomic_store_n(&r->cb_count, u->cb_count, __ATOMIC_RELAXED);

    if (short_read)
        __atomic_add_fetch(&r->underruns, 1, __ATOMIC_RELAXED);

    if (u->adaptive) {
        int32_t xruns = AAudioStream_getXRunCount(aq);
        int32_t burst = AAudioStream_getFramesPerBurst(aq);
        int32_t cur = AAudioStream_getBufferSizeInFrames(aq);

        if (xruns > o->last_xrun) {
            int32_t capf = AAudioStream_getBufferCapacityInFrames(aq);
            int32_t want = cur + (burst > 0 ? burst : 1);
            int32_t max_frames = u->max_ms > 0 ? u->max_ms * DA_RING_RATE / 1000 : 0;

            if (max_frames > 0 && want > max_frames) want = max_frames;
            if (want > capf) want = capf;
            if (want > cur) AAudioStream_setBufferSizeInFrames(aq, want);

            if (u->decay && o->last_decay_ns && now - o->last_decay_ns < DA_DECAY_PUNISH_NS) {
                if (want > o->decay_floor) o->decay_floor = want;
                if (o->decay_backoff < DA_DECAY_MAX_BACKOFF) o->decay_backoff *= 2;
            }
            o->last_xrun = xruns;
            o->last_xrun_ns = now;
        } else if (u->decay && burst > 0) {
            uint64_t quiet = DA_DECAY_QUIET_NS * o->decay_backoff;
            int32_t floor = o->base_buf_frames;

            if (o->decay_floor > floor) floor = o->decay_floor;
            if (cur > floor && o->last_xrun_ns && now - o->last_xrun_ns > quiet &&
                (!o->last_decay_ns || now - o->last_decay_ns > quiet)) {
                int32_t want = cur - burst;

                if (want < floor) want = floor;
                if (want < cur) {
                    AAudioStream_setBufferSizeInFrames(aq, want);
                    o->last_decay_ns = now;
                }
            }
        }
        if (short_read || starving) o->ran_dry = 1;
        /* The queue is the playing stream's. A callback that cannot have the lock leaves this to the next one. */
        if (!pthread_mutex_trylock(&u->lock)) {
            if (aq == u->aq) {
                if (o->ran_dry) {
                    int32_t target = __atomic_load_n(&r->target_frames, __ATOMIC_RELAXED);
                    int32_t want = target + (burst > 0 ? burst : numFrames);

                    if (want > u->ring_max_target) want = u->ring_max_target;
                    if (want > target)
                        __atomic_store_n(&r->target_frames, want, __ATOMIC_RELEASE);
                    o->ran_dry = 0;
                }
                __atomic_store_n(&r->hw_buf_frames, AAudioStream_getBufferSizeInFrames(aq), __ATOMIC_RELAXED);
            }
            pthread_mutex_unlock(&u->lock);
        }
    }

    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

/* It may still be on its way when its stream is replaced, so it only tells of its own stream. */
static void out_error_cb(AAudioStream *aq, void *user, aaudio_result_t error) {
    struct output *o = user;

    if (error != AAUDIO_ERROR_DISCONNECTED &&
        error != AAUDIO_ERROR_INVALID_STATE &&
        error != AAUDIO_ERROR_INVALID_HANDLE &&
        error != AAUDIO_ERROR_TIMEOUT)
        return;
    __atomic_store_n(&o->lost, 1, __ATOMIC_SEQ_CST);
    if (!__atomic_load_n(&o->u->suspended, __ATOMIC_SEQ_CST)) wake_reopen(o->u, "stream error");
}

/* The queue keeps what it has grown to, except from one layout to another: Android spatializes in longer bursts. */
static int32_t ring_target(struct userdata *u, struct output *o) {
    int32_t target = __atomic_load_n(&u->ring->target_frames, __ATOMIC_ACQUIRE);

    return o->other_layout || target < o->ring_floor ? o->ring_floor : target;
}

static aaudio_result_t open_speakers(struct userdata *u, uint32_t speakers, struct output **out) {
    struct output *o = &u->outputs[u->playing == &u->outputs[0]];    /* the one that is not playing */
    AAudioStreamBuilder *builder = NULL;
    AAudioStream *aq = NULL;
    aaudio_result_t res;
    int32_t capf, burst, want;

    res = AAudio_createStreamBuilder(&builder);
    if (res != AAUDIO_OK || !builder) return res != AAUDIO_OK ? res : AAUDIO_ERROR_NO_MEMORY;

    AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
    AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_SHARED);
    AAudioStreamBuilder_setPerformanceMode(builder, u->perf);
    if (__builtin_available(android 28, *))
        AAudioStreamBuilder_setUsage(builder, AAUDIO_USAGE_GAME);
    AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_FLOAT);
    da_ask_for_speakers(builder, speakers);
    AAudioStreamBuilder_setSampleRate(builder, DA_RING_RATE);
    o->u = u;
    o->lost = 0;
    AAudioStreamBuilder_setDataCallback(builder, out_cb, o);
    AAudioStreamBuilder_setErrorCallback(builder, out_error_cb, o);
    AAudioStreamBuilder_setBufferCapacityInFrames(builder, (u->max_ms > 0 ? u->max_ms : DA_DEFAULT_MAX_MS) * DA_RING_RATE / 1000);

    res = AAudioStreamBuilder_openStream(builder, &aq);
    AAudioStreamBuilder_delete(builder);
    if (res != AAUDIO_OK || !aq) {
        if (res == AAUDIO_OK) res = AAUDIO_ERROR_INTERNAL;
        pa_log("directaudio-native-sink: opening stream failed: %s (%d)", AAudio_convertResultToText(res), res);
        return res;
    }
    if (da_speakers_of(aq) != speakers) {
        AAudioStream_close(aq);
        return AAUDIO_ERROR_INVALID_FORMAT;
    }

    capf = AAudioStream_getBufferCapacityInFrames(aq);
    burst = AAudioStream_getFramesPerBurst(aq);
    want = (u->target_ms > 0 ? u->target_ms : DA_DEFAULT_MS) * DA_RING_RATE / 1000;
    if (burst > 0) {
        int32_t nb = (want + burst - 1) / burst;
        want = (nb < 1 ? 1 : nb) * burst;
        if (want < DA_MIN_BUFFER_BURSTS * burst) want = DA_MIN_BUFFER_BURSTS * burst;
    }
    if (want > capf) want = capf;
    if (want > 0) AAudioStream_setBufferSizeInFrames(aq, want);

    if (burst <= 0) burst = 192;
    u->ring_max_target = DA_RING_MAX_TARGET_MS * DA_RING_RATE / 1000;
    if (u->ring_max_target > (int32_t) u->ring->cap_frames) u->ring_max_target = (int32_t) u->ring->cap_frames;
    {
        int32_t floor = DA_RING_TARGET_BURSTS * burst;
        int32_t asked = (u->ring_ms > 0 ? u->ring_ms : DA_DEFAULT_RING_MS) * DA_RING_RATE / 1000;

        if (floor < asked) floor = asked;
        if (floor > u->ring_max_target) floor = u->ring_max_target;
        o->ring_floor = floor;
    }
    o->burst = burst;
    o->other_layout = u->aq && speakers != da_speakers_of(u->aq);
    o->ran_dry = 0;

    o->last_xrun = AAudioStream_getXRunCount(aq);
    o->base_buf_frames = AAudioStream_getBufferSizeInFrames(aq);
    o->decay_floor = 0;
    o->decay_backoff = 1;
    o->last_xrun_ns = now_ns();
    o->last_decay_ns = 0;

    res = AAudioStream_requestStart(aq);
    if (res != AAUDIO_OK) {
        pa_log("directaudio-native-sink: starting new stream failed: %s (%d)", AAudio_convertResultToText(res), res);
        AAudioStream_close(aq);
        return res;
    }

    pa_log("directaudio-native-sink: %sopen #%u: device buffer %d frames (%d ms), burst %d, capacity %d, performance mode %d (asked %d), ring target %d frames - Android adds its own output latency on top",
           speakers == DA_STEREO ? "" : "surround ", ++u->opens, o->base_buf_frames, o->base_buf_frames * 1000 / DA_RING_RATE, AAudioStream_getFramesPerBurst(aq),
           capf, AAudioStream_getPerformanceMode(aq), u->perf, (int) ring_target(u, o));

    __atomic_store_n(&u->last_cb_ns, now_ns(), __ATOMIC_SEQ_CST);
    u->wd_last_tick_ns = 0;
    __atomic_store_n(&u->ring->state, DA_RING_PLAYING, __ATOMIC_RELEASE);
    o->aq = aq;
    *out = o;
    return AAUDIO_OK;
}

static aaudio_result_t open_output(struct userdata *u, struct output **out) {
    uint32_t change = __atomic_load_n(&u->route_changes, __ATOMIC_SEQ_CST);
    uint32_t speakers = wanted_speakers(u);
    aaudio_result_t res = open_speakers(u, speakers, out);

    if (res != AAUDIO_OK && speakers != DA_STEREO) {
        pa_log("directaudio-native-sink: no surround output on this route; folding to stereo");
        res = open_speakers(u, DA_STEREO, out);
        if (res == AAUDIO_OK) {
            __atomic_store_n(&u->refused_at, change, __ATOMIC_SEQ_CST);
            speakers = DA_STEREO;
        }
    }
    if (res == AAUDIO_OK)
        __atomic_store_n(&u->asked_speakers, speakers, __ATOMIC_SEQ_CST);
    else
        __atomic_store_n(&u->layout_retry_ns, now_ns() + DA_LAYOUT_RETRY_NS, __ATOMIC_SEQ_CST);
    return res;
}

/* Returns the stream that played until now. The queue changes with the stream, so nothing sizes it for the other one. */
static AAudioStream *play_from(struct userdata *u, struct output *o) {
    struct da_ring *r = u->ring;
    AAudioStream *old;

    pthread_mutex_lock(&u->lock);
    old = u->aq;
    __atomic_store_n(&r->target_frames, ring_target(u, o), __ATOMIC_RELEASE);
    __atomic_store_n(&r->hw_burst, o->burst, __ATOMIC_RELAXED);
    __atomic_store_n(&r->hw_buf_frames, AAudioStream_getBufferSizeInFrames(o->aq), __ATOMIC_RELAXED);
    u->burst = o->burst;
    __atomic_store_n(&u->playing, o, __ATOMIC_SEQ_CST);
    __atomic_store_n(&u->aq, o->aq, __ATOMIC_SEQ_CST);
    if (__atomic_load_n(&u->suspended, __ATOMIC_SEQ_CST))
        AAudioStream_requestStop(o->aq);
    pthread_mutex_unlock(&u->lock);
    if (__atomic_load_n(&o->lost, __ATOMIC_SEQ_CST) && !__atomic_load_n(&u->suspended, __ATOMIC_SEQ_CST))
        wake_reopen(u, "stream lost before it played");
    return old;
}

static void *reopen_thread(void *user) {
    struct userdata *u = user;

    for (;;) {
        AAudioStream *old = NULL;
        struct output *neu;
        int working = REOPEN_WORKING, asked, lost;

        __atomic_store_n(&u->reopen, REOPEN_WORKING, __ATOMIC_SEQ_CST);
        if (u->dead) break;

        asked = __atomic_exchange_n(&u->reopen_asked, 0, __ATOMIC_SEQ_CST);
        lost = u->playing && __atomic_load_n(&u->playing->lost, __ATOMIC_SEQ_CST);
        if (lost) __atomic_store_n(&u->refused_at, 0, __ATOMIC_SEQ_CST);
        if (!asked && !lost)
            pa_log("directaudio-native-sink: the lost stream is replaced already");
        else if (open_output(u, &neu) == AAUDIO_OK)
            old = play_from(u, neu);
        else
            pa_log("directaudio-native-sink: reopen failed; keeping the old stream");

        if (old) {
            AAudioStream_requestStop(old);
            AAudioStream_close(old);
            pa_log("directaudio-native-sink: reopened the output on the current route");
        }

        /* An unload waits for this and then frees u. */
        if (__atomic_compare_exchange_n(&u->reopen, &working, REOPEN_IDLE, 0, __ATOMIC_SEQ_CST, __ATOMIC_SEQ_CST))
            return NULL;
        usleep(20000);
    }
    __atomic_store_n(&u->reopen, REOPEN_IDLE, __ATOMIC_SEQ_CST);
    return NULL;
}

static void wake_reopen(struct userdata *u, const char *why) {
    if (__atomic_exchange_n(&u->reopen, REOPEN_AGAIN, __ATOMIC_SEQ_CST) == REOPEN_IDLE) {
        pthread_t th;

        pa_log("directaudio-native-sink: reopen: %s", why);
        if (pthread_create(&th, NULL, reopen_thread, u))
            __atomic_store_n(&u->reopen, REOPEN_IDLE, __ATOMIC_SEQ_CST);
        else
            pthread_detach(th);
    }
}

static void request_reopen(struct userdata *u, const char *why) {
    __atomic_store_n(&u->reopen_asked, 1, __ATOMIC_SEQ_CST);
    wake_reopen(u, why);
}

static void await_reopen(struct userdata *u) {
    while (__atomic_load_n(&u->reopen, __ATOMIC_SEQ_CST) != REOPEN_IDLE)
        usleep(10000);
}

static int leave_mmap(struct userdata *u) {
    int left;

    pthread_mutex_lock(&u->lock);
    left = da_leave_mmap(u->aq);
    pthread_mutex_unlock(&u->lock);
    if (left) pa_log("directaudio-native-sink: leaving Android's shared memory output for its regular low-latency output");
    return left;
}

static void watchdog(struct userdata *u) {
    uint64_t now = now_ns(), last_cb, prev_tick;
    unsigned int cb;
    uint32_t frames;
    uint64_t stalled;

    if (!u->watchdog_on) return;
    if (!__atomic_load_n(&u->aq, __ATOMIC_SEQ_CST)) return;

    stalled = __atomic_load_n(&u->stall_state, __ATOMIC_SEQ_CST);
    prev_tick = u->wd_last_tick_ns;
    u->wd_last_tick_ns = now;
    cb = __atomic_load_n(&u->cb_count, __ATOMIC_SEQ_CST);
    frames = __atomic_load_n(&u->cb_frames, __ATOMIC_RELAXED);

    if (!prev_tick || now - prev_tick > 2 * DA_FREEZE_GAP_NS + 1000000000ull) {
        u->wd_last_cb = cb;
        da_pace_restart(&u->pace, frames, now);
        __atomic_store_n(&u->last_cb_ns, now, __ATOMIC_SEQ_CST);
        return;
    }
    if (cb != u->wd_last_cb) {
        u->wd_last_cb = cb;
        if (da_pace_too_slow(&u->pace, frames, DA_RING_RATE, now) && leave_mmap(u))
            request_reopen(u, "output far behind real time");
        return;
    }

    last_cb = __atomic_load_n(&u->last_cb_ns, __ATOMIC_SEQ_CST);
    if (!last_cb || now - last_cb < DA_CB_STALL_NS) return;

    __atomic_store_n(&u->last_cb_ns, now, __ATOMIC_SEQ_CST);
    if (__atomic_load_n(&u->cb_count, __ATOMIC_SEQ_CST) != cb) return;
    if (!__atomic_compare_exchange_n(&u->stall_state, &stalled, stalled + 1, 0, __ATOMIC_SEQ_CST, __ATOMIC_SEQ_CST)) return;
    if ((uint32_t) (stalled + 1) >= DA_HOST_RESTART_STALLS) {
        pa_log("directaudio-native-sink: no data callback after %u stream recoveries; restarting the audio host", (unsigned int) (stalled + 1));
        _exit(EXIT_FAILURE);
        return;
    }
    leave_mmap(u);
    request_reopen(u, "data callback stalled");
}

static void close_output(struct userdata *u) {
    AAudioStream *aq;

    u->dead = 1;
    await_reopen(u);    /* it may be about to put a new stream in place */
    pthread_mutex_lock(&u->lock);
    aq = u->aq;
    __atomic_store_n(&u->aq, NULL, __ATOMIC_SEQ_CST);
    pthread_mutex_unlock(&u->lock);
    if (aq) {
        AAudioStream_requestStop(aq);
        AAudioStream_close(aq);
    }
    await_reopen(u);    /* an error on the way out asks for another one */
}

static void read_speakers(struct userdata *u) {
    uint32_t output, speakers = da_read_speakers(u->speakers_control, &output);

    if (output != u->route_output || speakers != __atomic_load_n(&u->route_speakers, __ATOMIC_ACQUIRE)) {
        u->route_output = output;
        pa_log("directaudio-native-sink: speakers on this route: 0x%x", speakers);
        __atomic_store_n(&u->route_speakers, speakers, __ATOMIC_RELEASE);
        __atomic_add_fetch(&u->route_changes, 1, __ATOMIC_SEQ_CST);
    }
}

static void speakers_written(pa_mainloop_api *api, pa_io_event *event, int fd, pa_io_event_flags_t flags, void *userdata) {
    da_clear_watch(fd);
    read_speakers(userdata);
}

static void follow_speakers(struct userdata *u) {
    uint32_t speakers = wanted_speakers(u);

    if (speakers == __atomic_load_n(&u->asked_speakers, __ATOMIC_SEQ_CST) || __atomic_load_n(&u->reopen, __ATOMIC_SEQ_CST) != REOPEN_IDLE ||
        !__atomic_load_n(&u->aq, __ATOMIC_SEQ_CST) || now_ns() < __atomic_load_n(&u->layout_retry_ns, __ATOMIC_SEQ_CST))
        return;
    request_reopen(u, speakers == DA_STEREO ? "stereo" : "surround");
}

static void channel_map(pa_channel_map *map, uint32_t speakers) {
    static const pa_channel_position_t positions[] = {
        PA_CHANNEL_POSITION_FRONT_LEFT, PA_CHANNEL_POSITION_FRONT_RIGHT, PA_CHANNEL_POSITION_FRONT_CENTER,
        PA_CHANNEL_POSITION_LFE, PA_CHANNEL_POSITION_REAR_LEFT, PA_CHANNEL_POSITION_REAR_RIGHT,
        PA_CHANNEL_POSITION_FRONT_LEFT_OF_CENTER, PA_CHANNEL_POSITION_FRONT_RIGHT_OF_CENTER,
        PA_CHANNEL_POSITION_REAR_CENTER, PA_CHANNEL_POSITION_SIDE_LEFT, PA_CHANNEL_POSITION_SIDE_RIGHT,
        PA_CHANNEL_POSITION_TOP_CENTER, PA_CHANNEL_POSITION_TOP_FRONT_LEFT, PA_CHANNEL_POSITION_TOP_FRONT_CENTER,
        PA_CHANNEL_POSITION_TOP_FRONT_RIGHT, PA_CHANNEL_POSITION_TOP_REAR_LEFT, PA_CHANNEL_POSITION_TOP_REAR_CENTER,
        PA_CHANNEL_POSITION_TOP_REAR_RIGHT,
    };

    pa_channel_map_init(map);
    for (; speakers; speakers &= speakers - 1)
        map->map[map->channels++] = positions[__builtin_ctz(speakers)];
}

static pa_usec_t frames_to_usec(const struct userdata *u, int64_t frames) {
    return (pa_usec_t) (frames * (int64_t) PA_USEC_PER_SEC / (int64_t) u->ss.rate);
}

static pa_usec_t sink_latency(struct userdata *u) {
    return frames_to_usec(u, (int64_t) da_ring_avail(u->ring) + (u->ring->hw_buf_frames > 0 ? u->ring->hw_buf_frames : 0));
}

static void produce(struct userdata *u, uint32_t frames) {
    struct da_ring *r = u->ring;
    uint32_t w = __atomic_load_n(&r->widx, __ATOMIC_ACQUIRE);
    uint32_t pos = w % r->cap_frames;
    uint32_t first = PA_MIN(frames, r->cap_frames - pos);
    float *dst = r->data + (size_t) pos * u->ss.channels;
    size_t bytes = (size_t) frames * u->frame_size;

    if (PA_SINK_IS_OPENED(u->sink->thread_info.state)) {
        pa_memchunk chunk;
        const uint8_t *src;

        if (u->sink->thread_info.rewind_requested)
            pa_sink_process_rewind(u->sink, 0);
        pa_sink_render_full(u->sink, bytes, &chunk);
        src = pa_memblock_acquire_chunk(&chunk);
        memcpy(dst, src, (size_t) first * u->frame_size);
        if (frames > first)
            memcpy(r->data, src + (size_t) first * u->frame_size, (size_t) (frames - first) * u->frame_size);
        if (u->speakers != DA_STEREO && !u->surround && da_has_surround((const float*) src, frames, u->speakers))
            __atomic_store_n(&u->surround, 1, __ATOMIC_RELEASE);
        pa_memblock_release(chunk.memblock);
        pa_memblock_unref(chunk.memblock);
    } else {
        memset(dst, 0, (size_t) first * u->frame_size);
        if (frames > first)
            memset(r->data, 0, (size_t) (frames - first) * u->frame_size);
    }
    __atomic_store_n(&r->widx, w + frames, __ATOMIC_RELEASE);
}

static void service_ring(struct userdata *u) {
    struct da_ring *r = u->ring;
    uint32_t avail, space;
    int32_t target = __atomic_load_n(&r->target_frames, __ATOMIC_ACQUIRE);
    int32_t hw = __atomic_load_n(&r->hw_buf_frames, __ATOMIC_RELAXED);
    uint32_t under = __atomic_load_n(&r->underruns, __ATOMIC_RELAXED);
    pa_usec_t now = pa_rtclock_now();

    if (target <= 0) target = 2 * u->burst;
    avail = da_ring_avail(r);
    space = da_ring_space(r);
    if (avail < (uint32_t) target) {
        uint32_t want = PA_MIN((uint32_t) target - avail, space);

        if (want > 0)
            produce(u, want);
    }
    if (target != u->seen_target || hw != u->seen_hw_buf) {
        pa_sink_set_max_request_within_thread(u->sink, (size_t) target * u->frame_size);
        pa_sink_set_fixed_latency_within_thread(u->sink, frames_to_usec(u, (int64_t) target + (hw > 0 ? hw : 0)));
    }
    if (target != u->seen_target) {
        if (u->seen_target)
            pa_log("directaudio-native-sink: ring target %d -> %d frames (%d ms)", u->seen_target, target, target * 1000 / DA_RING_RATE);
        u->seen_target = target;
    }
    if (hw != u->seen_hw_buf) {
        if (u->seen_hw_buf)
            pa_log("directaudio-native-sink: device buffer %d -> %d frames (%d ms)", u->seen_hw_buf, hw, hw * 1000 / DA_RING_RATE);
        u->seen_hw_buf = hw;
    }
    if (u->settled_at && now >= u->settled_at) {
        int32_t xruns;

        pthread_mutex_lock(&u->lock);
        xruns = u->aq ? AAudioStream_getXRunCount(u->aq) : -1;
        pthread_mutex_unlock(&u->lock);
        pa_log("directaudio-native-sink: after 10 s: device buffer %d frames, ring target %d, ring underruns %u, stream xruns %d",
               hw, target, under, xruns);
        u->settled_at = 0;
    }
    if (under != u->seen_underruns && now - u->stats_at >= STATS_EVERY_USEC) {
        pa_log("directaudio-native-sink: %u ring underrun(s) so far, target %d frames, device buffer %d", under, target, hw);
        u->seen_underruns = under;
        u->stats_at = now;
    }
    follow_speakers(u);
    if (now >= u->next_watchdog) {
        watchdog(u);
        u->next_watchdog = now + WATCHDOG_TICK_USEC;
    }
}

static int sink_process_msg(pa_msgobject *o, int code, void *data, int64_t offset, pa_memchunk *chunk) {
    struct userdata *u = PA_SINK(o)->userdata;

    switch (code) {
        case PA_SINK_MESSAGE_GET_LATENCY:
            *((pa_usec_t*) data) = sink_latency(u);
            return 0;
    }
    return pa_sink_process_msg(o, code, data, offset, chunk);
}

static int sink_set_state_in_io_thread_cb(pa_sink *s, pa_sink_state_t new_state, pa_suspend_cause_t new_suspend_cause) {
    struct userdata *u = s->userdata;
    aaudio_result_t res = AAUDIO_OK;
    int lost = 1;

    if (new_state == PA_SINK_SUSPENDED && !u->suspended) {
        pthread_mutex_lock(&u->lock);
        __atomic_store_n(&u->suspended, 1, __ATOMIC_SEQ_CST);
        __atomic_store_n(&u->surround, 0, __ATOMIC_RELEASE);
        if (u->aq) {
            res = AAudioStream_requestStop(u->aq);
            if (res != AAUDIO_OK)
                pa_log("directaudio-native-sink: suspending stream failed: %s (%d)", AAudio_convertResultToText(res), res);
        }
        pthread_mutex_unlock(&u->lock);
        pa_rtpoll_set_timer_disabled(u->rtpoll);
        pa_log("directaudio-native-sink: suspended; output stopped");
    } else if (PA_SINK_IS_OPENED(new_state) && u->suspended) {
        pthread_mutex_lock(&u->lock);
        __atomic_store_n(&u->suspended, 0, __ATOMIC_SEQ_CST);
        u->primed = 0;
        __atomic_store_n(&u->last_cb_ns, now_ns(), __ATOMIC_SEQ_CST);
        u->wd_last_tick_ns = 0;
        if (u->aq) {
            aaudio_stream_state_t from = AAudioStream_getState(u->aq);
            res = AAudioStream_requestStart(u->aq);
            if (res != AAUDIO_OK)
                pa_log("directaudio-native-sink: resuming stream from state %d failed: %s (%d)",
                       from, AAudio_convertResultToText(res), res);
            if (res != AAUDIO_OK) __atomic_store_n(&u->playing->lost, 1, __ATOMIC_SEQ_CST);
            lost = __atomic_load_n(&u->playing->lost, __ATOMIC_SEQ_CST);
        }
        pthread_mutex_unlock(&u->lock);
        if (lost) request_reopen(u, "resume");
        pa_rtpoll_set_timer_relative(u->rtpoll, 0);
        pa_log("directaudio-native-sink: resumed");
    }
    return 0;
}

static void thread_func(void *userdata) {
    struct userdata *u = userdata;

    pa_log_debug("IO thread starting");
    pa_thread_mq_install(&u->thread_mq);
    if (setpriority(PRIO_PROCESS, (id_t) syscall(SYS_gettid), AUDIO_NICE) < 0)
        pa_log_debug("directaudio-native-sink: could not raise the IO thread's priority (%s)", strerror(errno));
    if (u->core->realtime_scheduling)
        pa_thread_make_realtime(u->core->realtime_priority);
    pa_rtpoll_set_timer_relative(u->rtpoll, 0);

    for (;;) {
        int ret;

        if (!u->suspended) {
            service_ring(u);
            pa_rtpoll_set_timer_relative(u->rtpoll, PA_MAX(frames_to_usec(u, u->burst) / 2, PA_USEC_PER_MSEC));
        }

        if ((ret = pa_rtpoll_run(u->rtpoll)) < 0)
            goto fail;
        if (ret == 0)
            goto finish;
    }

fail:
    pa_asyncmsgq_post(u->thread_mq.outq, PA_MSGOBJECT(u->core), PA_CORE_MESSAGE_UNLOAD_MODULE, u->module, 0, NULL, NULL);
    pa_asyncmsgq_wait_for(u->thread_mq.inq, PA_MESSAGE_SHUTDOWN);

finish:
    pa_log_debug("IO thread shutting down");
}

void pa__done(pa_module *m);

int pa__init(pa_module *m) {
    struct userdata *u = NULL;
    pa_modargs *ma = NULL;
    pa_sink_new_data data;
    pa_channel_map map;
    pa_cvolume volume;
    uint32_t perf = 1, buffer_ms = DA_DEFAULT_MS, max_ms = DA_DEFAULT_MAX_MS, ring_ms = DA_DEFAULT_RING_MS;
    uint32_t speakers = DA_STEREO;
    double linear_volume = 1.0;
    bool adaptive = true, decay = false, limiter = true, watchdog_on = true;
    struct output *first;
    aaudio_result_t res;
    uint32_t cap_frames;

    pa_assert(m);

    if (!(ma = pa_modargs_new(m->argument, valid_modargs))) {
        pa_log("Failed to parse module arguments.");
        goto fail;
    }
    if (pa_modargs_get_value_u32(ma, "performance_mode", &perf) < 0 || perf > 2) {
        pa_log("performance_mode must be 0, 1 or 2");
        goto fail;
    }
    if (pa_modargs_get_value_u32(ma, "buffer_ms", &buffer_ms) < 0 || buffer_ms == 0 || buffer_ms > 200) {
        pa_log("buffer_ms must be between 1 and 200");
        goto fail;
    }
    if (pa_modargs_get_value_u32(ma, "max_ms", &max_ms) < 0 || max_ms < buffer_ms || max_ms > 250) {
        pa_log("max_ms must be between buffer_ms and 250");
        goto fail;
    }
    if (pa_modargs_get_value_u32(ma, "ring_ms", &ring_ms) < 0 || ring_ms == 0 || ring_ms > 100) {
        pa_log("ring_ms must be between 1 and 100");
        goto fail;
    }
    if (pa_modargs_get_value_u32(ma, "speakers", &speakers) < 0 || da_layout_or_stereo(speakers) != speakers) {
        pa_log("speakers must be a speaker mask with a front left and a front right");
        goto fail;
    }
    if (pa_modargs_get_value_boolean(ma, "adaptive", &adaptive) < 0 ||
        pa_modargs_get_value_boolean(ma, "decay", &decay) < 0 ||
        pa_modargs_get_value_boolean(ma, "limiter", &limiter) < 0 ||
        pa_modargs_get_value_boolean(ma, "watchdog", &watchdog_on) < 0) {
        pa_log("adaptive, decay, limiter and watchdog must be 0 or 1");
        goto fail;
    }
    if (pa_modargs_get_value_double(ma, "volume", &linear_volume) < 0 || linear_volume < 0.0 || linear_volume > 10.0) {
        pa_log("volume must be a linear factor between 0 and 10");
        goto fail;
    }

    m->userdata = u = pa_xnew0(struct userdata, 1);
    u->core = m->core;
    u->module = m;
    u->speakers_watch = -1;
    u->perf = perf == 0 ? AAUDIO_PERFORMANCE_MODE_NONE : perf == 2 ? AAUDIO_PERFORMANCE_MODE_POWER_SAVING : AAUDIO_PERFORMANCE_MODE_LOW_LATENCY;
    u->target_ms = (int32_t) buffer_ms;
    u->max_ms = (int32_t) max_ms;
    u->ring_ms = (int32_t) ring_ms;
    u->adaptive = adaptive;
    u->decay = decay;
    u->limiter = limiter;
    u->watchdog_on = watchdog_on;
    u->ss.format = PA_SAMPLE_FLOAT32NE;
    u->ss.rate = DA_RING_RATE;
    u->ss.channels = (uint8_t) da_channels(speakers);
    u->speakers = speakers;
    u->route_speakers = DA_STEREO;
    u->frame_size = pa_frame_size(&u->ss);
    u->burst = 192;
    u->route_changes = 1;
    pthread_mutex_init(&u->lock, NULL);
    channel_map(&map, speakers);

    cap_frames = DA_RING_CAP_MS_LOCAL * DA_RING_RATE / 1000;
    u->ring = pa_xmalloc0(da_ring_bytes(cap_frames, u->ss.channels));
    u->ring->magic = DA_RING_MAGIC;
    u->ring->version = DA_RELAY_VERSION;
    u->ring->cap_frames = cap_frames;
    u->ring->rate = DA_RING_RATE;
    u->ring->channels = u->ss.channels;
    u->ring->speakers = speakers;
    u->ring->target_frames = 0;

    if ((res = open_output(u, &first)) != AAUDIO_OK) {
        pa_log("directaudio-native-sink: could not open the AAudio output (%s); is the daemon running on the Android side?", AAudio_convertResultToText(res));
        goto fail;
    }
    play_from(u, first);
    u->seen_hw_buf = u->outputs[0].base_buf_frames;
    u->seen_target = u->ring->target_frames;
    u->settled_at = pa_rtclock_now() + 10 * PA_USEC_PER_SEC;
    u->stats_at = pa_rtclock_now();

    u->rtpoll = pa_rtpoll_new();
    if (pa_thread_mq_init(&u->thread_mq, m->core->mainloop, u->rtpoll) < 0) {
        pa_log("pa_thread_mq_init() failed.");
        goto fail;
    }

    pa_sink_new_data_init(&data);
    data.driver = __FILE__;
    data.module = m;
    pa_sink_new_data_set_name(&data, pa_modargs_get_value(ma, "sink_name", DEFAULT_SINK_NAME));
    pa_sink_new_data_set_sample_spec(&data, &u->ss);
    pa_sink_new_data_set_channel_map(&data, &map);
    pa_cvolume_set(&volume, u->ss.channels, pa_sw_volume_from_linear(linear_volume));
    pa_sink_new_data_set_volume(&data, &volume);
    pa_proplist_sets(data.proplist, PA_PROP_DEVICE_STRING, "directaudio");
    pa_proplist_sets(data.proplist, PA_PROP_DEVICE_DESCRIPTION, "Android audio output (DirectAudio)");
    pa_proplist_sets(data.proplist, PA_PROP_DEVICE_CLASS, "sound");
    pa_proplist_sets(data.proplist, PA_PROP_DEVICE_API, "directaudio");
    if (pa_modargs_get_proplist(ma, "sink_properties", data.proplist, PA_UPDATE_REPLACE) < 0) {
        pa_log("Invalid properties");
        pa_sink_new_data_done(&data);
        goto fail;
    }
    u->sink = pa_sink_new(m->core, &data, PA_SINK_HARDWARE | PA_SINK_LATENCY);
    pa_sink_new_data_done(&data);
    if (!u->sink) {
        pa_log("Failed to create sink.");
        goto fail;
    }
    u->sink->parent.process_msg = sink_process_msg;
    u->sink->set_state_in_io_thread = sink_set_state_in_io_thread_cb;
    u->sink->userdata = u;
    pa_sink_set_asyncmsgq(u->sink, u->thread_mq.inq);
    pa_sink_set_rtpoll(u->sink, u->rtpoll);
    pa_sink_set_max_request(u->sink, (size_t) u->ring->target_frames * u->frame_size);
    pa_sink_set_fixed_latency(u->sink, frames_to_usec(u, (int64_t) u->ring->target_frames + u->outputs[0].base_buf_frames));

    if (!(u->thread = pa_thread_new("directaudio-native-sink", thread_func, u))) {
        pa_log("Failed to create thread.");
        goto fail;
    }
    u->android_volume = android_volume_new(u->sink, pa_modargs_get_value(ma, "control_dir", NULL));
    if (speakers != DA_STEREO) {
        u->speakers_control = pa_xstrdup(pa_modargs_get_value(ma, "speakers_control", NULL));
        u->speakers_watch = da_watch_speakers(u->speakers_control);
        if (u->speakers_watch >= 0)
            u->speakers_event = m->core->mainloop->io_new(m->core->mainloop, u->speakers_watch, PA_IO_EVENT_INPUT, speakers_written, u);
        else
            pa_log("directaudio-native-sink: the speakers stay as they are now: %s", strerror(errno));
        read_speakers(u);
    }
    pa_sink_put(u->sink);
    pa_modargs_free(ma);
    return 0;

fail:
    if (ma)
        pa_modargs_free(ma);
    pa__done(m);
    return -1;
}

int pa__get_n_used(pa_module *m) {
    struct userdata *u;

    pa_assert(m);
    pa_assert_se(u = m->userdata);
    return pa_sink_linked_by(u->sink);
}

void pa__done(pa_module *m) {
    struct userdata *u;

    pa_assert(m);
    if (!(u = m->userdata))
        return;
    android_volume_free(u->android_volume);
    u->android_volume = NULL;
    if (u->speakers_event)
        u->core->mainloop->io_free(u->speakers_event);
    if (u->speakers_watch >= 0)
        close(u->speakers_watch);
    if (u->sink)
        pa_sink_unlink(u->sink);
    if (u->thread) {
        pa_asyncmsgq_send(u->thread_mq.inq, NULL, PA_MESSAGE_SHUTDOWN, NULL, 0, NULL);
        pa_thread_free(u->thread);
    }
    pa_thread_mq_done(&u->thread_mq);
    if (u->sink)
        pa_sink_unref(u->sink);
    close_output(u);
    if (u->rtpoll)
        pa_rtpoll_free(u->rtpoll);
    pthread_mutex_destroy(&u->lock);
    pa_xfree(u->speakers_control);
    pa_xfree(u->ring);
    pa_xfree(u);
}
