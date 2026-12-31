/* The planes as surfaces of the app's Wayland compositor: the lowest one is a fullscreen window, each one above it a
 * subsurface. The compositor puts their buffers on Android's display layers as they are, as it does for any window. */
#define _GNU_SOURCE
#include "kms.h"
#include "color-management-v1-client-protocol.h"
#include "droiddeck-frame-acquire-v1-client-protocol.h"
#include "droiddeck-refresh-v1-client-protocol.h"
#include "linux-dmabuf-v1-client-protocol.h"
#include "presentation-time-client-protocol.h"
#include "single-pixel-buffer-v1-client-protocol.h"
#include "viewporter-client-protocol.h"
#include "xdg-shell-client-protocol.h"
#include <drm/drm_fourcc.h>
#include <errno.h>
#include <poll.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <sys/eventfd.h>
#include <time.h>
#include <unistd.h>

#define FREE_LIMIT_NS UINT64_C(50000000)  /* how long a flip waits for older pictures to be free */
#define FRAME_LIMIT_NS UINT64_C(250000000) /* how long for a compositor that draws nothing, as with the app hidden */

struct picture {
    uint32_t id, width, height;
    struct wl_buffer *buffer;
    int held;       /* the compositor has it */
    int removed;    /* the program no longer does */
    int solid;      /* its format has no alpha */
    int blank;      /* gamescope's transparent picture */
    uint64_t frame; /* the last one it was in */
    struct picture *next;
};

struct layer {
    struct wl_surface *surface;
    struct wl_subsurface *sub;
    struct wp_viewport *viewport;
    struct wp_color_management_surface_v1 *color;
    struct wl_buffer *shown;
    int32_t x, y, w, h;
    wl_fixed_t src[4];
    int solid;   /* the opaque region covers it */
    int colored; /* the generation of the HDR description on it, 0 for none */
};

struct screen screen;

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static struct wl_display *display;
static struct wl_compositor *compositor;
static struct wl_subcompositor *subcompositor;
static struct wp_viewporter *viewporter;
static struct xdg_wm_base *wm;
static struct zwp_linux_dmabuf_v1 *dmabuf;
static struct wp_presentation *presentation;
static struct wp_single_pixel_buffer_manager_v1 *pixels;
static struct droiddeck_refresh_v1 *refresh;
static struct droiddeck_frame_acquire_v1 *acquire;
static struct wp_color_manager_v1 *colors;
static struct wl_output *output;
static struct wl_buffer *black;
static struct xdg_surface *xdg;
static struct xdg_toplevel *window;
static struct layer layers[MAX_PLANES + 1];
static struct picture *all;
static int configured, wake = -1;

static struct wp_image_description_v1 *description;
static struct hdr described;
static int description_ready, generation;

/* The frame the program waits for */
static struct {
    int waiting, drawn;
    uint64_t number, user, since;
} flip;
static uint64_t frames;

/* Planes that Android has no layers for are drawn by the app, which copies the lowest one as well. Gamescope does that
 * better, and does when a test of the arrangement fails. */
#define COPIES_LIMIT 10
static int uncopied; /* whether a plane on its own reaches the panel as it is */
static uintptr_t copied, refused;
static int copies;
static uint64_t vblank, period = 16666667; /* when the panel last showed something, from the presentation times */

static uint64_t clock_ns(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (uint64_t)t.tv_sec * 1000000000 + (uint64_t)t.tv_nsec;
}

static void nudge(void) {
    uint64_t one = 1;
    if (write(wake, &one, sizeof(one)) < 0) return;
}

/* ---- pictures ---- */

static void picture_unlink(struct picture *p) {
    for (struct picture **at = &all; *at; at = &(*at)->next)
        if (*at == p) {
            *at = p->next;
            break;
        }
    wl_buffer_destroy(p->buffer);
    free(p);
}

static void on_release(void *data, struct wl_buffer *buffer) {
    struct picture *p = data;
    pthread_mutex_lock(&lock);
    uint32_t id = p->removed ? 0 : p->id;
    p->held = 0;
    for (size_t i = 0; i < COUNT(layers); i++)
        if (layers[i].shown == buffer) layers[i].shown = NULL;
    if (p->removed) picture_unlink(p);
    pthread_mutex_unlock(&lock);
    if (id) kms_picture_free(id, clock_ns());
}
static const struct wl_buffer_listener buffer_listener = {on_release};

struct picture *picture_add(uint32_t id, uint32_t w, uint32_t h, uint32_t format, uint64_t modifier, int n,
                            const int *fds, const uint32_t *offsets, const uint32_t *pitches) {
    struct picture *p = calloc(1, sizeof(*p));
    if (!p) return NULL;
    struct zwp_linux_buffer_params_v1 *params = zwp_linux_dmabuf_v1_create_params(dmabuf);
    for (int i = 0; i < n; i++)
        zwp_linux_buffer_params_v1_add(params, fds[i], (uint32_t)i, offsets[i], pitches[i], (uint32_t)(modifier >> 32), (uint32_t)modifier);
    p->id = id, p->width = w, p->height = h;
    p->solid = format == DRM_FORMAT_XRGB8888 || format == DRM_FORMAT_XBGR8888 || format == DRM_FORMAT_XRGB2101010 ||
               format == DRM_FORMAT_XBGR2101010 || format == DRM_FORMAT_XBGR16161616F;
    /* Gamescope keeps an empty picture where Steam's overlay goes, which costs a display controller nothing and Android a
     * copy of every frame. It is the only one with an alpha channel from before the first frame. */
    p->blank = !frames && !p->solid;
    p->buffer = zwp_linux_buffer_params_v1_create_immed(params, (int32_t)w, (int32_t)h, format, 0);
    zwp_linux_buffer_params_v1_destroy(params);
    wl_buffer_add_listener(p->buffer, &buffer_listener, p);
    pthread_mutex_lock(&lock);
    p->next = all, all = p;
    pthread_mutex_unlock(&lock);
    wl_display_flush(display);
    return p;
}

void picture_remove(struct picture *p) {
    pthread_mutex_lock(&lock);
    p->removed = 1;
    if (!p->held) picture_unlink(p);
    pthread_mutex_unlock(&lock);
}

/* ---- frames ---- */

/* Whether the pictures of the frame before the last are free. The program draws into those next. */
static int older_free(uint64_t frame) {
    for (struct picture *p = all; p; p = p->next)
        if (p->held && p->frame + 2 <= frame) return 0;
    return 1;
}

/* The last refresh of the panel up to now */
static uint64_t last_vblank(uint64_t at) {
    return vblank && at > vblank ? vblank + (at - vblank) / period * period : at;
}

/* Tells the program about its frame once that is due, and otherwise how many milliseconds to wait at most. */
static int flip_settle(void) {
    uint64_t at = clock_ns(), user = 0, limit;
    int due = 0, left = -1;
    pthread_mutex_lock(&lock);
    if (flip.waiting) {
        limit = flip.since + (flip.drawn ? FREE_LIMIT_NS : FRAME_LIMIT_NS);
        due = at >= limit || (flip.drawn && older_free(flip.number));
        if (due) flip.waiting = 0, user = flip.user;
        else left = (int)((limit - at) / 1000000) + 1;
    }
    at = last_vblank(at);
    pthread_mutex_unlock(&lock);
    if (due) kms_flipped(user, at);
    return left;
}

static void on_frame(void *data, struct wl_callback *callback, uint32_t ms) {
    (void)ms;
    wl_callback_destroy(callback);
    pthread_mutex_lock(&lock);
    if (flip.waiting && flip.number == (uint64_t)(uintptr_t)data) {
        flip.drawn = 1;
        flip.since = clock_ns();
    }
    pthread_mutex_unlock(&lock);
}
static const struct wl_callback_listener frame_listener = {on_frame};

static void on_sync_output(void *d, struct wp_presentation_feedback *f, struct wl_output *o) { (void)d, (void)f, (void)o; }
static void on_presented(void *data, struct wp_presentation_feedback *f, uint32_t hi, uint32_t lo, uint32_t ns, uint32_t next,
                         uint32_t seq_hi, uint32_t seq_lo, uint32_t flags) {
    (void)seq_hi, (void)seq_lo;
    const uintptr_t arrangement = (uintptr_t)data;
    const int direct = !!(flags & WP_PRESENTATION_FEEDBACK_KIND_ZERO_COPY);
    pthread_mutex_lock(&lock);
    if (!arrangement) uncopied = direct;
    else if (direct || !uncopied || arrangement != copied) copied = arrangement, copies = 0;
    else if (++copies == COPIES_LIMIT) refused = arrangement;
    vblank = ((uint64_t)hi << 32 | lo) * 1000000000 + ns;
    if (next) period = next;
    pthread_mutex_unlock(&lock);
    wp_presentation_feedback_destroy(f);
}
static void on_discarded(void *data, struct wp_presentation_feedback *f) {
    (void)data;
    wp_presentation_feedback_destroy(f);
}
static const struct wp_presentation_feedback_listener feedback_listener = {on_sync_output, on_presented, on_discarded};

static void layer_hide(struct layer *l) {
    if (!l->shown && !l->w) return;
    wl_surface_attach(l->surface, NULL, 0, 0);
    wl_surface_commit(l->surface);
    l->shown = NULL;
    l->w = 0;
}

static void layer_color(struct layer *l) {
    int wanted = described.on && description_ready ? generation : 0;
    if (!l->color || l->colored == wanted) return;
    if (wanted) wp_color_management_surface_v1_set_image_description(l->color, description, WP_COLOR_MANAGER_V1_RENDER_INTENT_PERCEPTUAL);
    else wp_color_management_surface_v1_unset_image_description(l->color);
    l->colored = wanted;
}

/* The compositor blends a surface with an alpha channel only when its client says of others that they are opaque. */
static void layer_solid(struct layer *l, int solid) {
    if (l->solid == solid) return;
    struct wl_region *all_of_it = NULL;
    if (solid) {
        all_of_it = wl_compositor_create_region(compositor);
        wl_region_add(all_of_it, 0, 0, INT32_MAX, INT32_MAX);
    }
    wl_surface_set_opaque_region(l->surface, all_of_it);
    if (all_of_it) wl_region_destroy(all_of_it);
    l->solid = solid;
}

static void layer_place(struct layer *l, int32_t x, int32_t y, uint32_t w, uint32_t h) {
    if (l->sub && (x != l->x || y != l->y)) wl_subsurface_set_position(l->sub, x, y);
    if ((int32_t)w != l->w || (int32_t)h != l->h) wp_viewport_set_destination(l->viewport, (int32_t)w, (int32_t)h);
    l->x = x, l->y = y, l->w = (int32_t)w, l->h = (int32_t)h;
}

static void layer_show(struct layer *l, const struct plane *p) {
    struct picture *pic = p->picture;
    wl_fixed_t src[4];
    int whole = !p->src[0] && !p->src[1] && p->src[2] == pic->width << 16 && p->src[3] == pic->height << 16;
    for (int i = 0; i < 4; i++) src[i] = whole ? wl_fixed_from_int(-1) : (wl_fixed_t)(p->src[i] >> 8);
    if (memcmp(src, l->src, sizeof(src))) {
        wp_viewport_set_source(l->viewport, src[0], src[1], src[2], src[3]);
        memcpy(l->src, src, sizeof(src));
    }
    layer_place(l, p->x, p->y, p->w, p->h);
    layer_color(l);
    layer_solid(l, l == layers || pic->solid);
    if (l->shown != pic->buffer) {
        wl_surface_attach(l->surface, pic->buffer, 0, 0);
        wl_surface_damage_buffer(l->surface, 0, 0, INT32_MAX, INT32_MAX);
        if (acquire && p->fence >= 0) droiddeck_frame_acquire_v1_set_acquire_fence(acquire, l->surface, pic->buffer, p->fence);
        l->shown = pic->buffer;
        pic->held = 1;
    }
    pic->frame = frames;
}

static void layer_black(struct layer *l) {
    layer_place(l, 0, 0, screen.width, screen.height);
    if (l->src[2] != wl_fixed_from_int(-1)) {
        for (int i = 0; i < 4; i++) l->src[i] = wl_fixed_from_int(-1);
        wp_viewport_set_source(l->viewport, l->src[0], l->src[1], l->src[2], l->src[3]);
    }
    layer_color(l);
    layer_solid(l, 1);
    if (l->shown == black) return;
    wl_surface_attach(l->surface, black, 0, 0);
    wl_surface_damage_buffer(l->surface, 0, 0, INT32_MAX, INT32_MAX);
    l->shown = black;
}

static void on_description_failed(void *data, struct wp_image_description_v1 *d, uint32_t cause, const char *text) {
    (void)data, (void)d;
    SAY("the compositor has no such HDR description: %u %s\n", cause, text);
}
static void on_description_ready(void *data, struct wp_image_description_v1 *d, uint32_t identity) {
    (void)data, (void)identity;
    pthread_mutex_lock(&lock);
    if (d == description) {
        description_ready = 1;
        /* The picture it belongs to is already there, and may be the last one for a while */
        for (size_t i = COUNT(layers); i-- > 0;) {
            layer_color(&layers[i]);
            wl_surface_commit(layers[i].surface);
        }
    }
    pthread_mutex_unlock(&lock);
}
static const struct wp_image_description_v1_listener description_listener = {on_description_failed, on_description_ready};

static void describe(const struct hdr *hdr) {
    if (!colors || !memcmp(hdr, &described, sizeof(described))) return;
    described = *hdr;
    description_ready = 0;
    if (description) wp_image_description_v1_destroy(description);
    description = NULL;
    if (!hdr->on) return;
    struct wp_image_description_creator_params_v1 *c = wp_color_manager_v1_create_parametric_creator(colors);
    wp_image_description_creator_params_v1_set_primaries_named(c, WP_COLOR_MANAGER_V1_PRIMARIES_BT2020);
    wp_image_description_creator_params_v1_set_tf_named(c, WP_COLOR_MANAGER_V1_TRANSFER_FUNCTION_ST2084_PQ);
    /* HDMI counts in 0.00002 and 0.0001 cd/m2, Wayland in 0.000001 and 0.0001 */
    if (hdr->primaries[0][0] && hdr->white[0])
        wp_image_description_creator_params_v1_set_mastering_display_primaries(
            c, hdr->primaries[0][0] * 20, hdr->primaries[0][1] * 20, hdr->primaries[1][0] * 20, hdr->primaries[1][1] * 20,
            hdr->primaries[2][0] * 20, hdr->primaries[2][1] * 20, hdr->white[0] * 20, hdr->white[1] * 20);
    if (hdr->max_luminance && hdr->max_luminance * 10000u > hdr->min_luminance)
        wp_image_description_creator_params_v1_set_mastering_luminance(c, hdr->min_luminance, hdr->max_luminance);
    if (hdr->max_cll) wp_image_description_creator_params_v1_set_max_cll(c, hdr->max_cll);
    if (hdr->max_fall) wp_image_description_creator_params_v1_set_max_fall(c, hdr->max_fall);
    description = wp_image_description_creator_params_v1_create(c);
    wp_image_description_v1_add_listener(description, &description_listener, NULL);
    generation++;
}

static void fence_wait(int fd) {
    struct pollfd p = {.fd = fd, .events = POLLIN};
    while (poll(&p, 1, 1000) < 0 && errno == EINTR) {}
}

/* A number for what lies where when that is more than one plane, 0 otherwise. The same on whichever planes it is put. */
static uintptr_t arrangement_of(const struct plane *planes, int n) {
    uint64_t sum = 0;
    int seen = 0;
    for (int i = 0; i < n; i++) {
        const struct plane *p = &planes[i];
        if (p->picture->blank) continue;
        const uint32_t parts[] = {(uint32_t)p->x, (uint32_t)p->y, p->w, p->h, p->src[2], p->src[3]};
        uint64_t h = 14695981039346656037u;
        for (size_t k = 0; k < COUNT(parts); k++) h = (h ^ parts[k]) * 1099511628211u;
        sum += h;
        seen++;
    }
    return seen > 1 ? (uintptr_t)(sum | 1) : 0;
}

int screen_can(const struct plane *planes, int n) {
    for (int i = 0; i < n; i++)
        if (planes[i].alpha < 1 && !planes[i].picture->blank) return 0; /* Wayland has no opacity for a surface */
    const uintptr_t arrangement = arrangement_of(planes, n);
    pthread_mutex_lock(&lock);
    const int can = !arrangement || arrangement != refused;
    pthread_mutex_unlock(&lock);
    return can;
}

static int above(const void *a, const void *b) { return ((const struct plane *)a)->zpos - ((const struct plane *)b)->zpos; }

int screen_show(const struct plane *planes, int n, const struct hdr *hdr, int event, uint64_t user) {
    struct plane sorted[MAX_PLANES];
    if (wl_display_get_error(display)) return -EIO;
    const uintptr_t arrangement = arrangement_of(planes, n);
    int shown = 0;
    for (int i = 0; i < n; i++)
        if (!planes[i].picture->blank) sorted[shown++] = planes[i];
    n = shown;
    qsort(sorted, (size_t)n, sizeof(*sorted), above);
    if (!acquire)
        for (int i = 0; i < n; i++)
            if (sorted[i].fence >= 0) fence_wait(sorted[i].fence);

    pthread_mutex_lock(&lock);
    frames++;
    describe(hdr);
    const int covered = n && !sorted[0].x && !sorted[0].y && sorted[0].w == screen.width && sorted[0].h == screen.height;
    int used = covered ? 0 : 1;
    if (event && presentation) /* on the lowest plane, not on the black below it */
        wp_presentation_feedback_add_listener(wp_presentation_feedback(presentation, layers[n ? used : 0].surface), &feedback_listener,
                                              (void *)arrangement);
    if (!covered) layer_black(&layers[0]);
    for (int i = 0; i < n; i++, used++) {
        layer_show(&layers[used], &sorted[i]);
        if (used) wl_surface_commit(layers[used].surface);
    }
    for (size_t i = (size_t)used; i < COUNT(layers); i++) layer_hide(&layers[i]);

    if (event) {
        flip.waiting = 1, flip.drawn = 0;
        flip.number = frames, flip.user = user, flip.since = clock_ns();
        wl_callback_add_listener(wl_surface_frame(layers[0].surface), &frame_listener, (void *)(uintptr_t)frames);
    }
    wl_surface_commit(layers[0].surface);
    pthread_mutex_unlock(&lock);
    wl_display_flush(display);
    nudge();
    return 0;
}

void screen_rate(uint32_t rate) {
    if (!refresh) return;
    droiddeck_refresh_v1_set_target(refresh, rate == screen.refresh ? 0 : rate, 0);
}

static void *run(void *unused) {
    (void)unused;
    struct pollfd p[2] = {{.fd = wl_display_get_fd(display), .events = POLLIN}, {.fd = wake, .events = POLLIN}};
    pthread_setname_np(pthread_self(), "ddkms");
    for (;;) {
        while (wl_display_prepare_read(display)) wl_display_dispatch_pending(display);
        int left = flip_settle();
        wl_display_flush(display);
        if (poll(p, 2, left) > 0 && p[0].revents) wl_display_read_events(display);
        else wl_display_cancel_read(display);
        if (p[1].revents) {
            uint64_t n;
            if (read(wake, &n, sizeof(n)) < 0) n = 0;
        }
        if (wl_display_dispatch_pending(display) < 0) {
            SAY("the connection to the compositor ended: %s\n", strerror(wl_display_get_error(display)));
            pthread_mutex_lock(&lock);
            int waiting = flip.waiting;
            flip.waiting = 0;
            pthread_mutex_unlock(&lock);
            if (waiting) kms_flipped(flip.user, clock_ns());
            return NULL;
        }
    }
}

/* ---- setting up ---- */

static void on_format(void *d, struct zwp_linux_dmabuf_v1 *z, uint32_t format) { (void)d, (void)z, (void)format; }
static void on_modifier(void *d, struct zwp_linux_dmabuf_v1 *z, uint32_t format, uint32_t hi, uint32_t lo) {
    (void)d, (void)z;
    int f = 0;
    while (f < screen.nformats && screen.formats[f].format != format) f++;
    if (f == MAX_FORMATS) return;
    if (f == screen.nformats) screen.formats[screen.nformats++].format = format;
    if (screen.formats[f].nmodifiers < MAX_MODIFIERS)
        screen.formats[f].modifiers[screen.formats[f].nmodifiers++] = (uint64_t)hi << 32 | lo;
}
static const struct zwp_linux_dmabuf_v1_listener dmabuf_listener = {on_format, on_modifier};

static void on_ping(void *d, struct xdg_wm_base *w, uint32_t serial) { (void)d, xdg_wm_base_pong(w, serial); }
static const struct xdg_wm_base_listener wm_listener = {on_ping};

static void on_configure(void *d, struct xdg_surface *s, uint32_t serial) {
    (void)d;
    xdg_surface_ack_configure(s, serial);
    configured = 1;
}
static const struct xdg_surface_listener xdg_listener = {on_configure};
static void on_window_configure(void *d, struct xdg_toplevel *t, int32_t w, int32_t h, struct wl_array *states) {
    (void)d, (void)t, (void)w, (void)h, (void)states;
}
static void on_window_close(void *d, struct xdg_toplevel *t) { (void)d, (void)t; }
static void on_window_bounds(void *d, struct xdg_toplevel *t, int32_t w, int32_t h) { (void)d, (void)t, (void)w, (void)h; }
static void on_window_can(void *d, struct xdg_toplevel *t, struct wl_array *a) { (void)d, (void)t, (void)a; }
static const struct xdg_toplevel_listener window_listener = {on_window_configure, on_window_close, on_window_bounds, on_window_can};

static void on_geometry(void *d, struct wl_output *o, int32_t x, int32_t y, int32_t w, int32_t h, int32_t s, const char *a, const char *b, int32_t t) {
    (void)d, (void)o, (void)x, (void)y, (void)w, (void)h, (void)s, (void)a, (void)b, (void)t;
}
static void on_mode(void *d, struct wl_output *o, uint32_t flags, int32_t w, int32_t h, int32_t mhz) {
    (void)d, (void)o;
    if (!(flags & WL_OUTPUT_MODE_CURRENT)) return;
    if (!screen.width) screen.width = (uint32_t)w, screen.height = (uint32_t)h;
    if (!screen.refresh) screen.refresh = (uint32_t)(mhz + 500) / 1000;
}
static void on_output_done(void *d, struct wl_output *o) { (void)d, (void)o; }
static void on_scale(void *d, struct wl_output *o, int32_t s) { (void)d, (void)o, (void)s; }
static const struct wl_output_listener output_listener = {on_geometry, on_mode, on_output_done, on_scale, NULL, NULL};

static void on_rate(void *d, struct droiddeck_refresh_v1 *r, uint32_t hz) {
    (void)d, (void)r;
    if (configured || screen.nrates == MAX_RATES || !hz) return;
    screen.rates[screen.nrates++] = hz;
}
static void on_rates_done(void *d, struct droiddeck_refresh_v1 *r) { (void)d, (void)r; }
static const struct droiddeck_refresh_v1_listener refresh_listener = {on_rate, on_rates_done};

static void on_clock(void *d, struct wp_presentation *p, uint32_t clock) {
    (void)d, (void)p;
    if (clock != CLOCK_MONOTONIC) presentation = NULL;
}
static const struct wp_presentation_listener presentation_listener = {on_clock};

static void on_intent(void *d, struct wp_color_manager_v1 *c, uint32_t v) { (void)d, (void)c, (void)v; }
static void on_transfer(void *d, struct wp_color_manager_v1 *c, uint32_t tf) {
    (void)d, (void)c;
    if (tf == WP_COLOR_MANAGER_V1_TRANSFER_FUNCTION_ST2084_PQ) screen.hdr = 1;
}
static void on_colors_done(void *d, struct wp_color_manager_v1 *c) { (void)d, (void)c; }
static const struct wp_color_manager_v1_listener colors_listener = {on_intent, on_intent, on_transfer, on_intent, on_colors_done};

static void on_global(void *d, struct wl_registry *r, uint32_t name, const char *i, uint32_t version) {
    (void)d;
#define IS(x) !strcmp(i, x##_interface.name)
#define TAKE(x, v) wl_registry_bind(r, name, &x##_interface, version < (v) ? version : (v))
    if (IS(wl_compositor)) compositor = TAKE(wl_compositor, 4);
    else if (IS(wl_subcompositor)) subcompositor = TAKE(wl_subcompositor, 1);
    else if (IS(wp_viewporter)) viewporter = TAKE(wp_viewporter, 1);
    else if (IS(wp_single_pixel_buffer_manager_v1)) pixels = TAKE(wp_single_pixel_buffer_manager_v1, 1);
    else if (IS(droiddeck_frame_acquire_v1)) {
        if (version >= 2) acquire = TAKE(droiddeck_frame_acquire_v1, 2);
    } else if (IS(xdg_wm_base)) xdg_wm_base_add_listener(wm = TAKE(xdg_wm_base, 1), &wm_listener, NULL);
    else if (IS(zwp_linux_dmabuf_v1)) zwp_linux_dmabuf_v1_add_listener(dmabuf = TAKE(zwp_linux_dmabuf_v1, 3), &dmabuf_listener, NULL);
    else if (IS(wp_presentation)) wp_presentation_add_listener(presentation = TAKE(wp_presentation, 1), &presentation_listener, NULL);
    else if (IS(droiddeck_refresh_v1)) droiddeck_refresh_v1_add_listener(refresh = TAKE(droiddeck_refresh_v1, 1), &refresh_listener, NULL);
    else if (IS(wp_color_manager_v1)) wp_color_manager_v1_add_listener(colors = TAKE(wp_color_manager_v1, 1), &colors_listener, NULL);
    else if (IS(wl_output)) {
        if (!output) wl_output_add_listener(output = TAKE(wl_output, 3), &output_listener, NULL);
    } else input_globals(r, name, i, version);
}
static void on_global_gone(void *d, struct wl_registry *r, uint32_t name) { (void)d, (void)r, (void)name; }
static const struct wl_registry_listener registry_listener = {on_global, on_global_gone};

int screen_open(void) {
    const char *size = getenv("DD_KMS_SIZE"), *socket = getenv("DD_KMS_DISPLAY");
    pthread_t thread;
    if (size && sscanf(size, "%ux%u", &screen.width, &screen.height) != 2) screen.width = screen.height = 0;
    display = wl_display_connect(socket && *socket ? socket : NULL);
    if (!display) {
        SAY("no compositor at %s: %s\n", socket ? socket : "the usual place", strerror(errno));
        return -1;
    }
    wl_registry_add_listener(wl_display_get_registry(display), &registry_listener, NULL);
    if (wl_display_roundtrip(display) < 0 || wl_display_roundtrip(display) < 0) return -1;
    if (!compositor || !subcompositor || !viewporter || !pixels || !wm || !dmabuf || !screen.nformats || !screen.width || !screen.refresh) {
        SAY("the compositor lacks something the display needs\n");
        return -1;
    }
    if (!screen.nrates) screen.rates[screen.nrates++] = screen.refresh;

    for (size_t i = 0; i < COUNT(layers); i++) {
        struct layer *l = &layers[i];
        l->surface = wl_compositor_create_surface(compositor);
        l->viewport = wp_viewporter_get_viewport(viewporter, l->surface);
        if (colors && screen.hdr) l->color = wp_color_manager_v1_get_surface(colors, l->surface);
        /* Later ones go on top. They change together with the window below them. */
        if (i) l->sub = wl_subcompositor_get_subsurface(subcompositor, l->surface, layers[0].surface);
    }
    black = wp_single_pixel_buffer_manager_v1_create_u32_rgba_buffer(pixels, 0, 0, 0, UINT32_MAX);
    xdg = xdg_wm_base_get_xdg_surface(wm, layers[0].surface);
    xdg_surface_add_listener(xdg, &xdg_listener, NULL);
    window = xdg_surface_get_toplevel(xdg);
    xdg_toplevel_add_listener(window, &window_listener, NULL);
    xdg_toplevel_set_app_id(window, "gamescope");
    xdg_toplevel_set_title(window, "gamescope");
    xdg_toplevel_set_fullscreen(window, NULL);
    wl_surface_commit(layers[0].surface);
    while (!configured)
        if (wl_display_dispatch(display) < 0) return -1;
    if ((wake = eventfd(0, EFD_CLOEXEC | EFD_NONBLOCK)) < 0 || pthread_create(&thread, NULL, run, NULL)) return -1;
    pthread_detach(thread);
    SAY("%ux%u at %u Hz, %d rates, %d formats%s%s\n", screen.width, screen.height, screen.refresh, screen.nrates, screen.nformats,
        screen.hdr ? ", HDR" : "", acquire ? ", fences" : "");
    return 0;
}
