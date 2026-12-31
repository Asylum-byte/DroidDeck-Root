/* The app's touches, keys and mouse for a program that takes its input from libinput, and the seat it opens its display
 * through. libseat and the part of libinput that a keyboard, a mouse and a touchscreen need are answered here, from the
 * compositor's wl_seat. The rest of libinput is for devices that are never there. */
#define _GNU_SOURCE
#include "kms.h"
#include "relative-pointer-unstable-v1-client-protocol.h"
#include <errno.h>
#include <libinput.h>
#include <libseat.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <sys/eventfd.h>
#include <time.h>
#include <unistd.h>

enum { KEYBOARD, POINTER, TOUCH, DEVICES };
enum { SLOTS = 16, QUEUE = 1024 };

struct libinput_device {
    int kind;
    const char *name;
    void *user;
} devices[DEVICES] = {
    {KEYBOARD, "DroidDeck keyboard", NULL}, {POINTER, "DroidDeck mouse", NULL}, {TOUCH, "DroidDeck touchscreen", NULL}};

struct libinput_event {
    enum libinput_event_type type;
    struct libinput_device *device;
    uint64_t time;
    uint32_t code, state;
    int32_t slot;
    double x, y;     /* 0 to 1 of the screen, or a distance */
    double ux, uy;   /* the distance as the mouse sent it */
    int axes;        /* bit per libinput_pointer_axis */
    double v120[2], scroll[2];
};

struct libinput {
    int references;
    void *user;
};
static struct libinput context;
static struct libseat {
    const struct libseat_seat_listener *listener;
    void *data;
    int enabled;
} the_seat;

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static struct libinput_event *queue[QUEUE];
static unsigned head, tail;
static int ready = -1, seat_ready = -1;

static struct wl_seat *seat;
static struct wl_keyboard *keyboard;
static struct wl_pointer *pointer;
static struct wl_touch *touch;
static struct zwp_relative_pointer_manager_v1 *relative_manager;
static struct zwp_relative_pointer_v1 *relative;
static int32_t slots[SLOTS]; /* the finger in each slot, plus one */
static struct libinput_event *axis;

static uint64_t now_us(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (uint64_t)t.tv_sec * 1000000 + (uint64_t)t.tv_nsec / 1000;
}

static struct libinput_event *event_new(enum libinput_event_type type, int device) {
    struct libinput_event *e = calloc(1, sizeof(*e));
    if (e) e->type = type, e->device = &devices[device], e->time = now_us();
    return e;
}

static void event_send(struct libinput_event *e) {
    uint64_t one = 1;
    if (!e) return;
    pthread_mutex_lock(&lock);
    if (head - tail == QUEUE) {
        /* Only a program that stopped reading gets here. It loses the oldest */
        free(queue[tail++ % QUEUE]);
    }
    queue[head++ % QUEUE] = e;
    int fd = ready;
    pthread_mutex_unlock(&lock);
    if (fd >= 0 && write(fd, &one, sizeof(one)) < 0) return;
}

/* ---- from the compositor ---- */

static void on_keymap(void *d, struct wl_keyboard *k, uint32_t format, int32_t fd, uint32_t size) {
    (void)d, (void)k, (void)format, (void)size;
    close(fd);
}
static void on_key(void *d, struct wl_keyboard *k, uint32_t serial, uint32_t ms, uint32_t key, uint32_t state) {
    (void)d, (void)k, (void)serial, (void)ms;
    struct libinput_event *e = event_new(LIBINPUT_EVENT_KEYBOARD_KEY, KEYBOARD);
    if (e) e->code = key, e->state = state;
    event_send(e);
}
static uint32_t down[32];
static int ndown;
static void on_key_tracked(void *d, struct wl_keyboard *k, uint32_t serial, uint32_t ms, uint32_t key, uint32_t state) {
    if (state == WL_KEYBOARD_KEY_STATE_PRESSED) {
        if (ndown < (int)COUNT(down)) down[ndown++] = key;
    } else {
        for (int i = 0; i < ndown; i++)
            if (down[i] == key) {
                down[i] = down[--ndown];
                break;
            }
    }
    on_key(d, k, serial, ms, key, state);
}
static void on_keyboard_enter(void *d, struct wl_keyboard *k, uint32_t serial, struct wl_surface *s, struct wl_array *keys) {
    (void)d, (void)k, (void)serial, (void)s, (void)keys;
}
static void on_keyboard_leave(void *d, struct wl_keyboard *k, uint32_t serial, struct wl_surface *s) {
    (void)s;
    while (ndown) on_key(d, k, serial, 0, down[--ndown], WL_KEYBOARD_KEY_STATE_RELEASED);
}
static void on_modifiers(void *d, struct wl_keyboard *k, uint32_t serial, uint32_t a, uint32_t b, uint32_t c, uint32_t g) {
    (void)d, (void)k, (void)serial, (void)a, (void)b, (void)c, (void)g;
}
static void on_repeat(void *d, struct wl_keyboard *k, int32_t rate, int32_t delay) { (void)d, (void)k, (void)rate, (void)delay; }
static const struct wl_keyboard_listener keyboard_listener = {on_keymap, on_keyboard_enter, on_keyboard_leave, on_key_tracked, on_modifiers, on_repeat};

static void pointer_to(wl_fixed_t x, wl_fixed_t y) {
    struct libinput_event *e = event_new(LIBINPUT_EVENT_POINTER_MOTION_ABSOLUTE, POINTER);
    if (e) e->x = wl_fixed_to_double(x) / screen.width, e->y = wl_fixed_to_double(y) / screen.height;
    event_send(e);
}
static void on_pointer_enter(void *d, struct wl_pointer *p, uint32_t serial, struct wl_surface *s, wl_fixed_t x, wl_fixed_t y) {
    (void)d, (void)s;
    wl_pointer_set_cursor(p, serial, NULL, 0, 0);
    if (!relative) pointer_to(x, y);
}
static void on_pointer_leave(void *d, struct wl_pointer *p, uint32_t serial, struct wl_surface *s) { (void)d, (void)p, (void)serial, (void)s; }
static void on_motion(void *d, struct wl_pointer *p, uint32_t ms, wl_fixed_t x, wl_fixed_t y) {
    (void)d, (void)p, (void)ms;
    if (!relative) pointer_to(x, y);
}
static void on_button(void *d, struct wl_pointer *p, uint32_t serial, uint32_t ms, uint32_t button, uint32_t state) {
    (void)d, (void)p, (void)serial, (void)ms;
    struct libinput_event *e = event_new(LIBINPUT_EVENT_POINTER_BUTTON, POINTER);
    if (e) e->code = button, e->state = state;
    event_send(e);
}
static struct libinput_event *axis_event(void) {
    if (!axis) axis = event_new(LIBINPUT_EVENT_POINTER_SCROLL_WHEEL, POINTER);
    return axis;
}
static void axis_flush(void) {
    if (!axis) return;
    for (int i = 0; i < 2; i++)
        if (axis->axes & 1 << i && axis->v120[i] == 0) axis->v120[i] = axis->scroll[i] * 12;
    event_send(axis);
    axis = NULL;
}
static void on_axis(void *d, struct wl_pointer *p, uint32_t ms, uint32_t which, wl_fixed_t value) {
    (void)d, (void)ms;
    struct libinput_event *e = which < 2 ? axis_event() : NULL;
    if (e) e->axes |= 1 << which, e->scroll[which] += wl_fixed_to_double(value);
    if (wl_pointer_get_version(p) < 5) axis_flush();
}
static void on_pointer_frame(void *d, struct wl_pointer *p) { (void)d, (void)p, axis_flush(); }
static void on_axis_source(void *d, struct wl_pointer *p, uint32_t source) { (void)d, (void)p, (void)source; }
static void on_axis_stop(void *d, struct wl_pointer *p, uint32_t ms, uint32_t which) { (void)d, (void)p, (void)ms, (void)which; }
static void on_axis_discrete(void *d, struct wl_pointer *p, uint32_t which, int32_t steps) {
    (void)d, (void)p;
    struct libinput_event *e = which < 2 ? axis_event() : NULL;
    if (e) e->axes |= 1 << which, e->v120[which] += steps * 120;
}
static const struct wl_pointer_listener pointer_listener = {
    .enter = on_pointer_enter, .leave = on_pointer_leave, .motion = on_motion, .button = on_button, .axis = on_axis,
    .frame = on_pointer_frame, .axis_source = on_axis_source, .axis_stop = on_axis_stop, .axis_discrete = on_axis_discrete};

/* The compositor sends these for a mouse that is held by the window. The program keeps its own cursor either way. */
static void on_relative(void *d, struct zwp_relative_pointer_v1 *r, uint32_t hi, uint32_t lo, wl_fixed_t x, wl_fixed_t y, wl_fixed_t ux, wl_fixed_t uy) {
    (void)d, (void)r;
    struct libinput_event *e = event_new(LIBINPUT_EVENT_POINTER_MOTION, POINTER);
    if (e) {
        e->time = (uint64_t)hi << 32 | lo;
        e->x = wl_fixed_to_double(x), e->y = wl_fixed_to_double(y);
        e->ux = wl_fixed_to_double(ux), e->uy = wl_fixed_to_double(uy);
    }
    event_send(e);
}
static const struct zwp_relative_pointer_v1_listener relative_listener = {on_relative};

static int slot_of(int32_t id, int take) {
    for (int i = 0; i < SLOTS; i++)
        if (slots[i] == id + 1) return i;
    for (int i = 0; take && i < SLOTS; i++)
        if (!slots[i]) {
            slots[i] = id + 1;
            return i;
        }
    return -1;
}
static void touch_event(enum libinput_event_type type, int slot, wl_fixed_t x, wl_fixed_t y) {
    struct libinput_event *e = event_new(type, TOUCH);
    if (e) e->slot = slot, e->x = wl_fixed_to_double(x) / screen.width, e->y = wl_fixed_to_double(y) / screen.height;
    event_send(e);
}
static void on_down(void *d, struct wl_touch *t, uint32_t serial, uint32_t ms, struct wl_surface *s, int32_t id, wl_fixed_t x, wl_fixed_t y) {
    (void)d, (void)t, (void)serial, (void)ms, (void)s;
    int slot = slot_of(id, 1);
    if (slot >= 0) touch_event(LIBINPUT_EVENT_TOUCH_DOWN, slot, x, y);
}
static void on_up(void *d, struct wl_touch *t, uint32_t serial, uint32_t ms, int32_t id) {
    (void)d, (void)t, (void)serial, (void)ms;
    int slot = slot_of(id, 0);
    if (slot < 0) return;
    slots[slot] = 0;
    touch_event(LIBINPUT_EVENT_TOUCH_UP, slot, 0, 0);
}
static void on_drag(void *d, struct wl_touch *t, uint32_t ms, int32_t id, wl_fixed_t x, wl_fixed_t y) {
    (void)d, (void)t, (void)ms;
    int slot = slot_of(id, 0);
    if (slot >= 0) touch_event(LIBINPUT_EVENT_TOUCH_MOTION, slot, x, y);
}
static void on_touch_frame(void *d, struct wl_touch *t) { (void)d, (void)t, touch_event(LIBINPUT_EVENT_TOUCH_FRAME, 0, 0, 0); }
static void on_cancel(void *d, struct wl_touch *t) {
    for (int i = 0; i < SLOTS; i++) {
        if (!slots[i]) continue;
        slots[i] = 0;
        touch_event(LIBINPUT_EVENT_TOUCH_CANCEL, i, 0, 0);
    }
    on_touch_frame(d, t);
}
static const struct wl_touch_listener touch_listener = {.down = on_down, .up = on_up, .motion = on_drag, .frame = on_touch_frame, .cancel = on_cancel};

void input_seat(struct wl_seat *s, uint32_t caps) {
    if (caps & WL_SEAT_CAPABILITY_KEYBOARD && !keyboard) wl_keyboard_add_listener(keyboard = wl_seat_get_keyboard(s), &keyboard_listener, NULL);
    if (caps & WL_SEAT_CAPABILITY_POINTER && !pointer) {
        wl_pointer_add_listener(pointer = wl_seat_get_pointer(s), &pointer_listener, NULL);
        if (relative_manager) {
            zwp_relative_pointer_v1_add_listener(relative = zwp_relative_pointer_manager_v1_get_relative_pointer(relative_manager, pointer),
                                                 &relative_listener, NULL);
        }
    }
    if (caps & WL_SEAT_CAPABILITY_TOUCH && !touch) wl_touch_add_listener(touch = wl_seat_get_touch(s), &touch_listener, NULL);
}
static void on_caps(void *d, struct wl_seat *s, uint32_t caps) { (void)d, input_seat(s, caps); }
static void on_seat_name(void *d, struct wl_seat *s, const char *name) { (void)d, (void)s, (void)name; }
static const struct wl_seat_listener seat_listener = {on_caps, on_seat_name};

void input_globals(struct wl_registry *registry, uint32_t name, const char *interface, uint32_t version) {
    if (!strcmp(interface, zwp_relative_pointer_manager_v1_interface.name))
        relative_manager = wl_registry_bind(registry, name, &zwp_relative_pointer_manager_v1_interface, 1);
    else if (!seat && !strcmp(interface, wl_seat_interface.name)) {
        seat = wl_registry_bind(registry, name, &wl_seat_interface, version < 5 ? version : 5);
        wl_seat_add_listener(seat, &seat_listener, NULL);
    }
}


/* ---- libseat ---- */

EXPORT struct libseat *libseat_open_seat(const struct libseat_seat_listener *listener, void *data) {
    uint64_t one = 1;
    the_seat.listener = listener, the_seat.data = data;
    if (kms_fd() < 0 || (seat_ready = eventfd(0, EFD_CLOEXEC | EFD_NONBLOCK)) < 0) return NULL;
    if (write(seat_ready, &one, sizeof(one)) < 0) return NULL;
    return &the_seat;
}
EXPORT int libseat_dispatch(struct libseat *s, int timeout) {
    uint64_t n;
    (void)timeout;
    if (read(seat_ready, &n, sizeof(n)) < 0) n = 0;
    if (s->enabled) return 0;
    s->enabled = 1;
    s->listener->enable_seat(s, s->data);
    return 1;
}
EXPORT int libseat_get_fd(struct libseat *s) { return (void)s, seat_ready; }
EXPORT const char *libseat_seat_name(struct libseat *s) { return (void)s, "seat0"; }
EXPORT int libseat_disable_seat(struct libseat *s) { return (void)s, 0; }
EXPORT int libseat_switch_session(struct libseat *s, int session) { return (void)s, (void)session, errno = ENOTSUP, -1; }
EXPORT int libseat_close_seat(struct libseat *s) {
    s->enabled = 0;
    close(seat_ready);
    seat_ready = -1;
    return 0;
}
EXPORT int libseat_open_device(struct libseat *s, const char *path, int *fd) {
    (void)s;
    if (strcmp(path, CARD)) return errno = ENODEV, -1;
    /* The program closes the one it gets, but what it asks of the display it asks of this very number */
    *fd = kms_fd();
    return *fd < 0 ? (errno = ENODEV, -1) : 1;
}
EXPORT int libseat_close_device(struct libseat *s, int id) { return (void)s, (void)id, 0; }

/* ---- libinput ---- */

EXPORT struct libinput *libinput_udev_create_context(const struct libinput_interface *i, void *user, struct udev *udev) {
    (void)i, (void)udev;
    pthread_mutex_lock(&lock);
    context.references = 1, context.user = user;
    if (ready < 0) ready = eventfd(0, EFD_CLOEXEC | EFD_NONBLOCK);
    pthread_mutex_unlock(&lock);
    return ready < 0 ? NULL : &context;
}
EXPORT int libinput_udev_assign_seat(struct libinput *l, const char *name) {
    (void)l, (void)name;
    for (int i = 0; i < DEVICES; i++) event_send(event_new(LIBINPUT_EVENT_DEVICE_ADDED, i));
    return 0;
}
EXPORT int libinput_get_fd(struct libinput *l) { return (void)l, ready; }
EXPORT int libinput_dispatch(struct libinput *l) {
    uint64_t n;
    (void)l;
    if (read(ready, &n, sizeof(n)) < 0) n = 0;
    return 0;
}
EXPORT struct libinput_event *libinput_get_event(struct libinput *l) {
    (void)l;
    pthread_mutex_lock(&lock);
    struct libinput_event *e = head == tail ? NULL : queue[tail++ % QUEUE];
    pthread_mutex_unlock(&lock);
    return e;
}
EXPORT void libinput_event_destroy(struct libinput_event *e) { free(e); }
EXPORT struct libinput *libinput_ref(struct libinput *l) { return l->references++, l; }
EXPORT struct libinput *libinput_unref(struct libinput *l) { return l && --l->references ? l : NULL; }
EXPORT int libinput_resume(struct libinput *l) { return (void)l, 0; }
EXPORT void libinput_suspend(struct libinput *l) { (void)l; }
EXPORT void libinput_log_set_handler(struct libinput *l, libinput_log_handler h) { (void)l, (void)h; }
EXPORT void libinput_log_set_priority(struct libinput *l, enum libinput_log_priority p) { (void)l, (void)p; }

EXPORT enum libinput_event_type libinput_event_get_type(struct libinput_event *e) { return e->type; }
EXPORT struct libinput *libinput_event_get_context(struct libinput_event *e) { return (void)e, &context; }
EXPORT struct libinput_device *libinput_event_get_device(struct libinput_event *e) { return e->device; }
#define SAME(kind) \
    EXPORT struct libinput_event_##kind *libinput_event_get_##kind##_event(struct libinput_event *e) { return (void *)e; }
SAME(keyboard)
SAME(pointer)
SAME(touch)
#define GET(type, kind, field, from) \
    EXPORT type libinput_event_##kind##_get_##field(struct libinput_event_##kind *k) { \
        struct libinput_event *e = (void *)k; \
        return from; \
    }
GET(uint32_t, keyboard, time, (uint32_t)(e->time / 1000))
GET(uint64_t, keyboard, time_usec, e->time)
GET(uint32_t, keyboard, key, e->code)
GET(enum libinput_key_state, keyboard, key_state, (enum libinput_key_state)e->state)
GET(uint32_t, pointer, time, (uint32_t)(e->time / 1000))
GET(uint64_t, pointer, time_usec, e->time)
GET(double, pointer, dx, e->x)
GET(double, pointer, dy, e->y)
GET(double, pointer, dx_unaccelerated, e->ux)
GET(double, pointer, dy_unaccelerated, e->uy)
GET(uint32_t, pointer, button, e->code)
GET(enum libinput_button_state, pointer, button_state, (enum libinput_button_state)e->state)
GET(enum libinput_pointer_axis_source, pointer, axis_source, ((void)e, LIBINPUT_POINTER_AXIS_SOURCE_WHEEL))
GET(uint32_t, touch, time, (uint32_t)(e->time / 1000))
GET(uint64_t, touch, time_usec, e->time)
GET(int32_t, touch, slot, e->slot)
GET(int32_t, touch, seat_slot, e->slot)
#undef GET
#define SCALED(kind, field, from) \
    EXPORT double libinput_event_##kind##_get_##field##_transformed(struct libinput_event_##kind *k, uint32_t size) { \
        return ((struct libinput_event *)(void *)k)->from * size; \
    }
SCALED(pointer, absolute_x, x)
SCALED(pointer, absolute_y, y)
SCALED(touch, x, x)
SCALED(touch, y, y)
#undef SCALED
#define AXIS(type, name, from) \
    EXPORT type libinput_event_pointer_##name(struct libinput_event_pointer *k, enum libinput_pointer_axis a) { \
        struct libinput_event *e = (void *)k; \
        return from; \
    }
AXIS(int, has_axis, !!(e->axes & 1 << a))
AXIS(double, get_scroll_value, e->scroll[a])
AXIS(double, get_scroll_value_v120, e->v120[a])
AXIS(double, get_axis_value, e->scroll[a])
AXIS(double, get_axis_value_discrete, e->v120[a] / 120)

EXPORT struct libinput_device *libinput_device_ref(struct libinput_device *d) { return d; }
EXPORT struct libinput_device *libinput_device_unref(struct libinput_device *d) { return (void)d, NULL; }
EXPORT void libinput_device_set_user_data(struct libinput_device *d, void *user) { d->user = user; }
EXPORT void *libinput_device_get_user_data(struct libinput_device *d) { return d->user; }
EXPORT const char *libinput_device_get_name(struct libinput_device *d) { return d->name; }
EXPORT const char *libinput_device_get_sysname(struct libinput_device *d) { return (void)d, "event0"; }
EXPORT const char *libinput_device_get_output_name(struct libinput_device *d) { return (void)d, NULL; }
EXPORT unsigned int libinput_device_get_id_vendor(struct libinput_device *d) { return (void)d, 0; }
EXPORT unsigned int libinput_device_get_id_product(struct libinput_device *d) { return (void)d, 0; }
EXPORT unsigned int libinput_device_get_id_bustype(struct libinput_device *d) { return (void)d, 0; }
EXPORT struct udev_device *libinput_device_get_udev_device(struct libinput_device *d) { return (void)d, NULL; }
EXPORT void libinput_device_led_update(struct libinput_device *d, enum libinput_led leds) { (void)d, (void)leds; }
EXPORT int libinput_device_config_scroll_get_natural_scroll_enabled(struct libinput_device *d) { return (void)d, 0; }
EXPORT int libinput_device_get_size(struct libinput_device *d, double *w, double *h) {
    if (d->kind != TOUCH) return -1;
    *w = screen.mm_width, *h = screen.mm_height;
    return 0;
}
EXPORT int libinput_device_has_capability(struct libinput_device *d, enum libinput_device_capability c) {
    return (d->kind == KEYBOARD && c == LIBINPUT_DEVICE_CAP_KEYBOARD) || (d->kind == POINTER && c == LIBINPUT_DEVICE_CAP_POINTER) ||
           (d->kind == TOUCH && c == LIBINPUT_DEVICE_CAP_TOUCH);
}
