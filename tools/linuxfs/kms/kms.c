/* The kernel's display interface for a program that has none: Android gives its screen to no app's Linux programs.
 * One screen, one CRTC and a few planes, atomic commits only. The device's descriptor is a socket, on which the
 * program reads the events the kernel would send; ioctl() on it is answered here. screen.c shows the planes. */
#define _GNU_SOURCE
#include "kms.h"
#include <dlfcn.h>
#include <drm/drm.h>
#include <drm/drm_fourcc.h>
#include <drm/drm_mode.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <unistd.h>
#include <xf86drm.h>

enum { CRTC = 1, CONNECTOR, ENCODER, PLANE, OBJECTS = PLANE + MAX_PLANES };
enum { K_CRTC, K_CONNECTOR, K_PLANE };
enum { FIRST_PICTURE = 64, MAX_PICTURES = 1024, MAX_HANDLES = 1024, MAX_BLOBS = 256 };
enum { OVERLAY, PRIMARY }; /* the kernel's plane types */
enum { BLOB_FORMATS = 1, BLOB_EDID, FIRST_BLOB };

enum prop_id {
    P_NONE,
    P_ACTIVE,
    P_MODE_ID,
    P_CONNECTOR_CRTC,
    P_DPMS,
    P_EDID,
    P_ORIENTATION,
    P_COLORSPACE,
    P_HDR,
    P_TYPE,
    P_FB,
    P_CRTC,
    P_SRC_X,
    P_SRC_Y,
    P_SRC_W,
    P_SRC_H,
    P_X,
    P_Y,
    P_W,
    P_H,
    P_FENCE,
    P_FORMATS,
    P_ZPOS,
    P_ALPHA,
    PROPS
};

struct choice {
    uint64_t value;
    const char *name;
};
static const struct choice plane_types[] = {{OVERLAY, "Overlay"}, {PRIMARY, "Primary"}};
static const struct choice dpms[] = {{0, "On"}, {1, "Standby"}, {2, "Suspend"}, {3, "Off"}};
static const struct choice orientations[] = {{0, "Normal"}, {1, "Upside Down"}, {2, "Left Side Up"}, {3, "Right Side Up"}};
static const struct choice colorspaces[] = {{0, "Default"}, {9, "BT2020_RGB"}};

static const struct prop {
    const char *name;
    int kind;
    uint32_t flags;
    uint64_t low, high;
    const struct choice *choices;
    uint32_t nchoices;
} props[PROPS] = {
#define ATOMIC DRM_MODE_PROP_ATOMIC
#define FIXED DRM_MODE_PROP_IMMUTABLE
#define RANGE DRM_MODE_PROP_RANGE
#define BLOB DRM_MODE_PROP_BLOB
#define ENUM DRM_MODE_PROP_ENUM
#define SIGNED DRM_MODE_PROP_SIGNED_RANGE
#define OBJECT DRM_MODE_PROP_OBJECT
    [P_ACTIVE] = {"ACTIVE", K_CRTC, RANGE | ATOMIC, 0, 1},
    [P_MODE_ID] = {"MODE_ID", K_CRTC, BLOB | ATOMIC},
    [P_CONNECTOR_CRTC] = {"CRTC_ID", K_CONNECTOR, OBJECT | ATOMIC, DRM_MODE_OBJECT_CRTC},
    [P_DPMS] = {"DPMS", K_CONNECTOR, ENUM, .choices = dpms, .nchoices = COUNT(dpms)},
    [P_EDID] = {"EDID", K_CONNECTOR, BLOB | FIXED},
    [P_ORIENTATION] = {"panel orientation", K_CONNECTOR, ENUM | FIXED, .choices = orientations, .nchoices = COUNT(orientations)},
    [P_COLORSPACE] = {"Colorspace", K_CONNECTOR, ENUM, .choices = colorspaces, .nchoices = COUNT(colorspaces)},
    [P_HDR] = {"HDR_OUTPUT_METADATA", K_CONNECTOR, BLOB},
    [P_TYPE] = {"type", K_PLANE, ENUM | FIXED, .choices = plane_types, .nchoices = COUNT(plane_types)},
    [P_FB] = {"FB_ID", K_PLANE, OBJECT | ATOMIC, DRM_MODE_OBJECT_FB},
    [P_CRTC] = {"CRTC_ID", K_PLANE, OBJECT | ATOMIC, DRM_MODE_OBJECT_CRTC},
    [P_SRC_X] = {"SRC_X", K_PLANE, RANGE | ATOMIC, 0, UINT32_MAX},
    [P_SRC_Y] = {"SRC_Y", K_PLANE, RANGE | ATOMIC, 0, UINT32_MAX},
    [P_SRC_W] = {"SRC_W", K_PLANE, RANGE | ATOMIC, 0, UINT32_MAX},
    [P_SRC_H] = {"SRC_H", K_PLANE, RANGE | ATOMIC, 0, UINT32_MAX},
    [P_X] = {"CRTC_X", K_PLANE, SIGNED | ATOMIC, (uint64_t)INT32_MIN, INT32_MAX},
    [P_Y] = {"CRTC_Y", K_PLANE, SIGNED | ATOMIC, (uint64_t)INT32_MIN, INT32_MAX},
    [P_W] = {"CRTC_W", K_PLANE, RANGE | ATOMIC, 0, INT32_MAX},
    [P_H] = {"CRTC_H", K_PLANE, RANGE | ATOMIC, 0, INT32_MAX},
    [P_FENCE] = {"IN_FENCE_FD", K_PLANE, SIGNED | ATOMIC, (uint64_t)-1, INT32_MAX},
    [P_FORMATS] = {"IN_FORMATS", K_PLANE, BLOB | FIXED},
    [P_ZPOS] = {"zpos", K_PLANE, RANGE | FIXED, 0, MAX_PLANES - 1},
    [P_ALPHA] = {"alpha", K_PLANE, RANGE, 0, 0xffff},
};

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static int device = -1, events = -1; /* the program's end of the socket, and ours */
static int in_flight;
static uint32_t shown_rate, flips;
static uint64_t now[OBJECTS][PROPS];
static struct picture *pictures[MAX_PICTURES];
static struct {
    int fd; /* 0: free */
    dev_t dev;
    ino_t ino;
} handles[MAX_HANDLES];
static struct {
    uint32_t size;
    void *data;
} blobs[MAX_BLOBS];

static int kind_of(uint32_t object) {
    return object == CRTC ? K_CRTC : object == CONNECTOR ? K_CONNECTOR : object >= PLANE && object < OBJECTS ? K_PLANE : -1;
}

static int has(uint32_t object, uint32_t prop) {
    if (!prop || prop >= PROPS || props[prop].kind != kind_of(object)) return 0;
    return screen.hdr || (prop != P_COLORSPACE && prop != P_HDR);
}

static struct drm_mode_modeinfo mode_at(uint32_t refresh) {
    struct drm_mode_modeinfo m = {.vrefresh = refresh, .type = DRM_MODE_TYPE_DRIVER};
    m.hdisplay = (uint16_t)screen.width;
    m.hsync_start = (uint16_t)(m.hdisplay + 8);
    m.hsync_end = (uint16_t)(m.hsync_start + 8);
    m.htotal = (uint16_t)(m.hsync_end + 8);
    m.vdisplay = (uint16_t)screen.height;
    m.vsync_start = (uint16_t)(m.vdisplay + 4);
    m.vsync_end = (uint16_t)(m.vsync_start + 4);
    m.vtotal = (uint16_t)(m.vsync_end + 4);
    m.clock = (uint32_t)((uint64_t)m.htotal * m.vtotal * refresh / 1000);
    if (refresh == screen.refresh) m.type |= DRM_MODE_TYPE_PREFERRED;
    snprintf(m.name, sizeof(m.name), "%ux%u", screen.width, screen.height);
    return m;
}

/* As much as the program has room for, and how much there is: all of the listing calls work like that. */
static void list(uint64_t to, uint32_t *room, const void *from, uint32_t n, size_t each) {
    if (to && *room) memcpy((void *)(uintptr_t)to, from, (*room < n ? *room : n) * each);
    *room = n;
}

static int blob_set(uint32_t id, const void *data, size_t size) {
    void *copy = malloc(size);
    if (!copy) return -ENOMEM;
    memcpy(copy, data, size);
    blobs[id].data = copy;
    blobs[id].size = (uint32_t)size;
    return 0;
}

static int make_formats(void) {
    uint64_t modifiers[64], masks[64] = {0};
    uint32_t formats[MAX_FORMATS] = {0}, n = 0;
    for (int f = 0; f < screen.nformats; f++) {
        formats[f] = screen.formats[f].format;
        for (int m = 0; m < screen.formats[f].nmodifiers; m++) {
            uint32_t at = 0;
            while (at < n && modifiers[at] != screen.formats[f].modifiers[m]) at++;
            if (at == n && n == COUNT(modifiers)) continue;
            if (at == n) modifiers[n++] = screen.formats[f].modifiers[m];
            masks[at] |= UINT64_C(1) << f;
        }
    }
    struct {
        struct drm_format_modifier_blob head;
        uint32_t formats[MAX_FORMATS];
        struct drm_format_modifier modifiers[COUNT(modifiers)];
    } b = {.head = {.version = FORMAT_BLOB_CURRENT, .count_formats = (uint32_t)screen.nformats, .count_modifiers = n}};
    b.head.formats_offset = (uint32_t)((char *)b.formats - (char *)&b);
    b.head.modifiers_offset = (uint32_t)((char *)b.modifiers - (char *)&b);
    memcpy(b.formats, formats, sizeof(formats[0]) * (size_t)screen.nformats);
    for (uint32_t i = 0; i < n; i++) b.modifiers[i] = (struct drm_format_modifier){.formats = masks[i], .modifier = modifiers[i]};
    return blob_set(BLOB_FORMATS, &b, b.head.modifiers_offset + n * sizeof(b.modifiers[0]));
}

/* An EDID 1.4 block, and with HDR a CTA-861 one that says so. */
static int make_edid(void) {
    static const uint8_t head[8] = {0, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0};
    static const uint8_t srgb[10] = {0xee, 0x91, 0xa3, 0x54, 0x4c, 0x99, 0x26, 0x0f, 0x50, 0x54};
    uint8_t e[256] = {0};
    struct drm_mode_modeinfo m = mode_at(screen.refresh);
    uint32_t clock = m.clock / 10 > 0xffff ? 0xffff : m.clock / 10;
    memcpy(e, head, 8);
    uint16_t maker = (uint16_t)(('D' - '@') << 10 | ('R' - '@') << 5 | ('D' - '@'));
    e[8] = (uint8_t)(maker >> 8), e[9] = (uint8_t)maker;
    e[10] = 1, e[16] = 1, e[17] = 36, e[18] = 1, e[19] = 4;
    e[20] = 0xa5;
    e[21] = (uint8_t)((screen.mm_width + 5) / 10), e[22] = (uint8_t)((screen.mm_height + 5) / 10);
    e[23] = 120, e[24] = 0x06;
    memcpy(e + 25, srgb, sizeof(srgb));
    memset(e + 38, 1, 16);
    uint8_t *d = e + 54;
    uint32_t hblank = (uint32_t)(m.htotal - m.hdisplay), vblank = (uint32_t)(m.vtotal - m.vdisplay);
    d[0] = (uint8_t)clock, d[1] = (uint8_t)(clock >> 8);
    d[2] = (uint8_t)m.hdisplay, d[3] = (uint8_t)hblank, d[4] = (uint8_t)((m.hdisplay >> 8) << 4);
    d[5] = (uint8_t)m.vdisplay, d[6] = (uint8_t)vblank, d[7] = (uint8_t)((m.vdisplay >> 8) << 4);
    d[8] = 8, d[9] = 8, d[10] = 0x44;
    d[12] = (uint8_t)screen.mm_width, d[13] = (uint8_t)screen.mm_height;
    d[14] = (uint8_t)(((screen.mm_width >> 8) & 15) << 4 | ((screen.mm_height >> 8) & 15));
    d[17] = 0x18;
    static const uint8_t name[18] = {0, 0, 0, 0xfc, 0, 'D', 'r', 'o', 'i', 'd', 'D', 'e', 'c', 'k', '\n', ' ', ' ', ' '};
    static const uint8_t nothing[5] = {0, 0, 0, 0x10, 0};
    memcpy(e + 72, name, sizeof(name));
    memcpy(e + 90, nothing, sizeof(nothing));
    memcpy(e + 108, nothing, sizeof(nothing));
    e[126] = screen.hdr ? 1 : 0;
    if (screen.hdr) {
        /* Colorimetry: BT.2020 RGB. HDR static metadata: SDR and PQ, 1000 nits peak, 400 average, 0.01 lowest */
        static const uint8_t cta[] = {2, 3, 15, 0, 0xe3, 5, 0x80, 0, 0xe6, 6, 5, 1, 138, 96, 8};
        memcpy(e + 128, cta, sizeof(cta));
    }
    for (int block = 0; block <= e[126]; block++) {
        uint8_t sum = 0;
        for (int i = 0; i < 127; i++) sum = (uint8_t)(sum + e[block * 128 + i]);
        e[block * 128 + 127] = (uint8_t)-sum;
    }
    return blob_set(BLOB_EDID, e, e[126] ? 256 : 128);
}

HIDDEN int kms_fd(void) {
    pthread_mutex_lock(&lock);
    if (device < 0) {
        int pair[2];
        if (screen_open() == 0 && make_formats() == 0 && make_edid() == 0 &&
            socketpair(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0, pair) == 0) {
            now[CONNECTOR][P_EDID] = BLOB_EDID;
            for (uint32_t i = 0; i < MAX_PLANES; i++) {
                now[PLANE + i][P_TYPE] = i ? OVERLAY : PRIMARY;
                now[PLANE + i][P_FENCE] = (uint64_t)-1;
                now[PLANE + i][P_FORMATS] = BLOB_FORMATS;
                now[PLANE + i][P_ZPOS] = i;
                now[PLANE + i][P_ALPHA] = 0xffff;
            }
            events = pair[1];
            __atomic_store_n(&device, pair[0], __ATOMIC_RELEASE);
        }
    }
    int fd = device;
    pthread_mutex_unlock(&lock);
    return fd;
}

HIDDEN void kms_flipped(uint64_t user, uint64_t ns) {
    struct drm_event_vblank e = {.base = {DRM_EVENT_FLIP_COMPLETE, sizeof(e)}, .user_data = user,
                                 .tv_sec = (uint32_t)(ns / 1000000000), .tv_usec = (uint32_t)(ns % 1000000000 / 1000),
                                 .crtc_id = CRTC};
    pthread_mutex_lock(&lock);
    in_flight = 0;
    e.sequence = ++flips;
    pthread_mutex_unlock(&lock);
    send(events, &e, sizeof(e), MSG_NOSIGNAL);
}

/* Android still reads a picture for a while after the next one is up. The event the kernel has for a frame that was
 * waited for tells which picture is free: a program that does not ask for these skips them. */
HIDDEN void kms_picture_free(uint32_t id, uint64_t ns) {
    struct drm_event_crtc_sequence e = {.base = {DRM_EVENT_CRTC_SEQUENCE, sizeof(e)}, .user_data = id, .time_ns = (int64_t)ns};
    send(events, &e, sizeof(e), MSG_NOSIGNAL | MSG_DONTWAIT);
}

static int prop_get(struct drm_mode_get_property *g) {
    if (!g->prop_id || g->prop_id >= PROPS) return -ENOENT;
    const struct prop *p = &props[g->prop_id];
    uint64_t range[2] = {p->low, p->high};
    g->flags = p->flags;
    snprintf(g->name, sizeof(g->name), "%s", p->name);
    if (p->choices) {
        uint64_t values[4];
        struct drm_mode_property_enum names[4] = {0};
        for (uint32_t i = 0; i < p->nchoices; i++) {
            values[i] = names[i].value = p->choices[i].value;
            snprintf(names[i].name, sizeof(names[i].name), "%s", p->choices[i].name);
        }
        list(g->values_ptr, &g->count_values, values, p->nchoices, sizeof(values[0]));
        list(g->enum_blob_ptr, &g->count_enum_blobs, names, p->nchoices, sizeof(names[0]));
        return 0;
    }
    g->count_enum_blobs = 0;
    uint32_t n = p->flags & BLOB ? 0 : (p->flags & DRM_MODE_PROP_EXTENDED_TYPE) == OBJECT ? 1 : 2;
    list(g->values_ptr, &g->count_values, range, n, sizeof(range[0]));
    return 0;
}

static int props_of(uint32_t object, uint64_t ids_to, uint64_t values_to, uint32_t *count) {
    uint32_t ids[PROPS], n = 0, room = *count;
    uint64_t values[PROPS];
    for (uint32_t p = 1; p < PROPS; p++)
        if (has(object, p)) ids[n] = p, values[n++] = now[object][p];
    list(ids_to, count, ids, n, sizeof(ids[0]));
    list(values_to, &room, values, n, sizeof(values[0]));
    return 0;
}

static struct picture **picture_of(uint64_t id) {
    if (id < FIRST_PICTURE || id >= FIRST_PICTURE + MAX_PICTURES) return NULL;
    return &pictures[id - FIRST_PICTURE];
}

static int handle_add(struct drm_prime_handle *p) {
    struct stat st;
    int empty = -1;
    if (fstat(p->fd, &st)) return -errno;
    for (int i = 0; i < MAX_HANDLES; i++) {
        if (!handles[i].fd) {
            if (empty < 0) empty = i;
        } else if (handles[i].dev == st.st_dev && handles[i].ino == st.st_ino) {
            p->handle = (uint32_t)i + 1;
            return 0;
        }
    }
    if (empty < 0) return -ENOMEM;
    int fd = fcntl(p->fd, F_DUPFD_CLOEXEC, 3);
    if (fd < 0) return -errno;
    handles[empty].fd = fd;
    handles[empty].dev = st.st_dev;
    handles[empty].ino = st.st_ino;
    p->handle = (uint32_t)empty + 1;
    return 0;
}

static int handle_fd(uint32_t handle) {
    return handle && handle <= MAX_HANDLES ? handles[handle - 1].fd : 0;
}

static int fb_add(struct drm_mode_fb_cmd2 *c) {
    uint64_t modifier = c->flags & DRM_MODE_FB_MODIFIERS ? c->modifier[0] : DRM_FORMAT_MOD_INVALID;
    int fds[4], n = 0, format = 0;
    while (format < screen.nformats && screen.formats[format].format != c->pixel_format) format++;
    if (format == screen.nformats || !c->width || !c->height) return -EINVAL;
    for (; n < 4 && c->handles[n]; n++)
        if (!(fds[n] = handle_fd(c->handles[n]))) return -ENOENT;
    if (!n) return -EINVAL;
    for (uint32_t i = 0; i < MAX_PICTURES; i++) {
        if (pictures[i]) continue;
        pictures[i] = picture_add(FIRST_PICTURE + i, c->width, c->height, c->pixel_format, modifier, n, fds, c->offsets, c->pitches);
        if (!pictures[i]) return -ENOMEM;
        c->fb_id = FIRST_PICTURE + i;
        return 0;
    }
    return -ENOSPC;
}

static int fb_remove(uint32_t id) {
    struct picture **p = picture_of(id);
    if (!p || !*p) return -ENOENT;
    for (uint32_t i = 0; i < MAX_PLANES; i++)
        if (now[PLANE + i][P_FB] == id) now[PLANE + i][P_FB] = now[PLANE + i][P_CRTC] = 0;
    picture_remove(*p);
    *p = NULL;
    return 0;
}

static void read_hdr(uint64_t blob, struct hdr *hdr) {
    memset(hdr, 0, sizeof(*hdr));
    if (blob >= MAX_BLOBS || !blobs[blob].data || blobs[blob].size < sizeof(struct hdr_output_metadata)) return;
    const struct hdr_metadata_infoframe *m = &((const struct hdr_output_metadata *)blobs[blob].data)->hdmi_metadata_type1;
    if (m->eotf != 2) return;
    hdr->on = 1;
    for (int i = 0; i < 3; i++) hdr->primaries[i][0] = m->display_primaries[i].x, hdr->primaries[i][1] = m->display_primaries[i].y;
    hdr->white[0] = m->white_point.x, hdr->white[1] = m->white_point.y;
    hdr->max_luminance = m->max_display_mastering_luminance;
    hdr->min_luminance = m->min_display_mastering_luminance;
    hdr->max_cll = m->max_cll, hdr->max_fall = m->max_fall;
}

static int atomic(const struct drm_mode_atomic *a) {
    const uint32_t *object = (const uint32_t *)(uintptr_t)a->objs_ptr;
    const uint32_t *count = (const uint32_t *)(uintptr_t)a->count_props_ptr;
    const uint32_t *id = (const uint32_t *)(uintptr_t)a->props_ptr;
    const uint64_t *value = (const uint64_t *)(uintptr_t)a->prop_values_ptr;
    static uint64_t next[OBJECTS][PROPS];
    struct plane planes[MAX_PLANES];
    struct hdr hdr;
    int n = 0;

    memcpy(next, now, sizeof(next));
    for (uint32_t i = 0; i < MAX_PLANES; i++) next[PLANE + i][P_FENCE] = (uint64_t)-1;
    for (uint32_t i = 0, k = 0; i < a->count_objs; i++)
        for (uint32_t c = count[i]; c--; k++) {
            if (!has(object[i], id[k])) return -ENOENT;
            if (props[id[k]].flags & FIXED && value[k] != now[object[i]][id[k]]) return -EINVAL;
            next[object[i]][id[k]] = value[k];
        }

    const uint64_t mode = next[CRTC][P_MODE_ID];
    const int on = next[CRTC][P_ACTIVE] && next[CONNECTOR][P_CONNECTOR_CRTC];
    if (on && (mode >= MAX_BLOBS || blobs[mode].size != sizeof(struct drm_mode_modeinfo))) return -EINVAL;
    if (memcmp(next[CRTC], now[CRTC], sizeof(now[CRTC])) && !(a->flags & DRM_MODE_ATOMIC_ALLOW_MODESET)) return -EINVAL;
    if (a->flags & DRM_MODE_PAGE_FLIP_EVENT && !next[CRTC][P_ACTIVE]) return -EINVAL;
    for (uint32_t i = 0; i < MAX_PLANES; i++) {
        const uint64_t *v = next[PLANE + i];
        if (!v[P_FB] != !v[P_CRTC]) return -EINVAL;
        if (!v[P_FB]) continue;
        struct picture **p = picture_of(v[P_FB]);
        if (!p || !*p) return -ENOENT;
        if (!v[P_W] || !v[P_H] || !v[P_SRC_W] || !v[P_SRC_H]) return -EINVAL;
        planes[n++] = (struct plane){.picture = *p, .zpos = (int)v[P_ZPOS], .x = (int32_t)v[P_X], .y = (int32_t)v[P_Y],
                                     .w = (uint32_t)v[P_W], .h = (uint32_t)v[P_H], .fence = (int32_t)v[P_FENCE],
                                     .src = {(uint32_t)v[P_SRC_X], (uint32_t)v[P_SRC_Y], (uint32_t)v[P_SRC_W], (uint32_t)v[P_SRC_H]},
                                     .alpha = (double)v[P_ALPHA] / 0xffff};
    }
    if (a->flags & DRM_MODE_ATOMIC_TEST_ONLY) return 0;
    if (in_flight) return -EBUSY;

    read_hdr(next[CONNECTOR][P_HDR], &hdr);
    if (on) {
        uint32_t rate = ((const struct drm_mode_modeinfo *)blobs[mode].data)->vrefresh;
        if (rate != shown_rate) screen_rate(shown_rate = rate);
    }
    int event = !!(a->flags & DRM_MODE_PAGE_FLIP_EVENT);
    in_flight = event;
    int r = screen_show(planes, on ? n : 0, &hdr, event, a->user_data);
    if (r) {
        in_flight = 0;
        return r;
    }
    memcpy(now, next, sizeof(now));
    return 0;
}

static int connector_get(struct drm_mode_get_connector *c) {
    static const uint32_t encoder = ENCODER;
    struct drm_mode_modeinfo modes[MAX_RATES + 1];
    uint32_t n = 0;
    if (c->connector_id != CONNECTOR) return -ENOENT;
    modes[n++] = mode_at(screen.refresh);
    for (int i = screen.nrates - 1; i >= 0; i--)
        if (screen.rates[i] != screen.refresh) modes[n++] = mode_at(screen.rates[i]);
    list(c->modes_ptr, &c->count_modes, modes, n, sizeof(modes[0]));
    list(c->encoders_ptr, &c->count_encoders, &encoder, 1, sizeof(encoder));
    props_of(CONNECTOR, c->props_ptr, c->prop_values_ptr, &c->count_props);
    c->encoder_id = ENCODER;
    c->connector_type = DRM_MODE_CONNECTOR_eDP, c->connector_type_id = 1;
    c->connection = 1, c->subpixel = 1;
    c->mm_width = screen.mm_width, c->mm_height = screen.mm_height;
    return 0;
}

static int cap_get(struct drm_get_cap *c) {
    switch (c->capability) {
    case DRM_CAP_PRIME: c->value = DRM_PRIME_CAP_IMPORT | DRM_PRIME_CAP_EXPORT; return 0;
    case DRM_CAP_TIMESTAMP_MONOTONIC:
    case DRM_CAP_ADDFB2_MODIFIERS:
    case DRM_CAP_CRTC_IN_VBLANK_EVENT: c->value = 1; return 0;
    case DRM_CAP_CURSOR_WIDTH:
    case DRM_CAP_CURSOR_HEIGHT: c->value = 256; return 0;
    }
    c->value = 0;
    return 0;
}

static int answer(unsigned nr, void *arg) {
    static const uint32_t crtc = CRTC, connector = CONNECTOR, encoder = ENCODER;
    uint32_t planes[MAX_PLANES], formats[MAX_FORMATS];
    switch (nr) {
    case _IOC_NR(DRM_IOCTL_VERSION): {
        struct drm_version *v = arg;
        size_t room = v->name_len;
        if (room && v->name) memcpy(v->name, "droiddeck", room < 9 ? room : 9);
        v->name_len = 9, v->date_len = v->desc_len = 0;
        v->version_major = 1, v->version_minor = v->version_patchlevel = 0;
        return 0;
    }
    case _IOC_NR(DRM_IOCTL_GET_MAGIC): ((struct drm_auth *)arg)->magic = 1; return 0;
    case _IOC_NR(DRM_IOCTL_AUTH_MAGIC):
    case _IOC_NR(DRM_IOCTL_SET_MASTER):
    case _IOC_NR(DRM_IOCTL_DROP_MASTER): return 0;
    case _IOC_NR(DRM_IOCTL_GET_CAP): return cap_get(arg);
    case _IOC_NR(DRM_IOCTL_SET_CLIENT_CAP): {
        uint64_t what = ((struct drm_set_client_cap *)arg)->capability;
        return what == DRM_CLIENT_CAP_ATOMIC || what == DRM_CLIENT_CAP_UNIVERSAL_PLANES ? 0 : -EOPNOTSUPP;
    }
    case _IOC_NR(DRM_IOCTL_PRIME_FD_TO_HANDLE): return handle_add(arg);
    case _IOC_NR(DRM_IOCTL_PRIME_HANDLE_TO_FD): {
        struct drm_prime_handle *p = arg;
        int fd = handle_fd(p->handle);
        if (!fd) return -ENOENT;
        p->fd = fcntl(fd, p->flags & DRM_CLOEXEC ? F_DUPFD_CLOEXEC : F_DUPFD, 3);
        return p->fd < 0 ? -errno : 0;
    }
    case _IOC_NR(DRM_IOCTL_GEM_CLOSE): {
        uint32_t handle = ((struct drm_gem_close *)arg)->handle;
        if (!handle_fd(handle)) return -EINVAL;
        close(handles[handle - 1].fd);
        handles[handle - 1].fd = 0;
        return 0;
    }
    case _IOC_NR(DRM_IOCTL_MODE_GETRESOURCES): {
        struct drm_mode_card_res *r = arg;
        list(r->crtc_id_ptr, &r->count_crtcs, &crtc, 1, 4);
        list(r->connector_id_ptr, &r->count_connectors, &connector, 1, 4);
        list(r->encoder_id_ptr, &r->count_encoders, &encoder, 1, 4);
        r->count_fbs = 0;
        r->min_width = r->min_height = 1, r->max_width = r->max_height = 16384;
        return 0;
    }
    case _IOC_NR(DRM_IOCTL_MODE_GETCRTC): {
        struct drm_mode_crtc *c = arg;
        if (c->crtc_id != CRTC) return -ENOENT;
        c->fb_id = (uint32_t)now[PLANE][P_FB], c->x = c->y = c->gamma_size = 0;
        c->mode_valid = 1;
        c->mode = mode_at(shown_rate ? shown_rate : screen.refresh);
        return 0;
    }
    case _IOC_NR(DRM_IOCTL_MODE_GETENCODER): {
        struct drm_mode_get_encoder *e = arg;
        if (e->encoder_id != ENCODER) return -ENOENT;
        *e = (struct drm_mode_get_encoder){ENCODER, DRM_MODE_ENCODER_TMDS, CRTC, 1, 0};
        return 0;
    }
    case _IOC_NR(DRM_IOCTL_MODE_GETCONNECTOR): return connector_get(arg);
    case _IOC_NR(DRM_IOCTL_MODE_GETPROPERTY): return prop_get(arg);
    case _IOC_NR(DRM_IOCTL_MODE_GETPROPBLOB): {
        struct drm_mode_get_blob *g = arg;
        if (g->blob_id >= MAX_BLOBS || !blobs[g->blob_id].data) return -ENOENT;
        list(g->data, &g->length, blobs[g->blob_id].data, blobs[g->blob_id].size, 1);
        return 0;
    }
    case _IOC_NR(DRM_IOCTL_MODE_CREATEPROPBLOB): {
        struct drm_mode_create_blob *c = arg;
        if (!c->length || c->length > 1 << 20) return -EINVAL;
        for (uint32_t i = FIRST_BLOB; i < MAX_BLOBS; i++) {
            if (blobs[i].data) continue;
            c->blob_id = i;
            return blob_set(i, (const void *)(uintptr_t)c->data, c->length);
        }
        return -ENOMEM;
    }
    case _IOC_NR(DRM_IOCTL_MODE_DESTROYPROPBLOB): {
        uint32_t id = ((struct drm_mode_destroy_blob *)arg)->blob_id;
        if (id < FIRST_BLOB || id >= MAX_BLOBS || !blobs[id].data) return -ENOENT;
        /* The kernel keeps a blob that is part of the state */
        if (id == now[CRTC][P_MODE_ID]) now[CRTC][P_MODE_ID] = 0;
        if (id == now[CONNECTOR][P_HDR]) now[CONNECTOR][P_HDR] = 0;
        free(blobs[id].data);
        blobs[id].data = NULL;
        blobs[id].size = 0;
        return 0;
    }
    case _IOC_NR(DRM_IOCTL_MODE_GETPLANERESOURCES): {
        struct drm_mode_get_plane_res *r = arg;
        for (uint32_t i = 0; i < MAX_PLANES; i++) planes[i] = PLANE + i;
        list(r->plane_id_ptr, &r->count_planes, planes, MAX_PLANES, 4);
        return 0;
    }
    case _IOC_NR(DRM_IOCTL_MODE_GETPLANE): {
        struct drm_mode_get_plane *p = arg;
        if (kind_of(p->plane_id) != K_PLANE) return -ENOENT;
        for (int i = 0; i < screen.nformats; i++) formats[i] = screen.formats[i].format;
        list(p->format_type_ptr, &p->count_format_types, formats, (uint32_t)screen.nformats, 4);
        p->crtc_id = (uint32_t)now[p->plane_id][P_CRTC], p->fb_id = (uint32_t)now[p->plane_id][P_FB];
        p->possible_crtcs = 1, p->gamma_size = 0;
        return 0;
    }
    case _IOC_NR(DRM_IOCTL_MODE_OBJ_GETPROPERTIES): {
        struct drm_mode_obj_get_properties *g = arg;
        if (kind_of(g->obj_id) < 0) return -ENOENT;
        return props_of(g->obj_id, g->props_ptr, g->prop_values_ptr, &g->count_props);
    }
    case _IOC_NR(DRM_IOCTL_MODE_ADDFB2): return fb_add(arg);
    case _IOC_NR(DRM_IOCTL_MODE_RMFB): return fb_remove(*(uint32_t *)arg);
    case _IOC_NR(DRM_IOCTL_MODE_ATOMIC): return atomic(arg);
    }
    return -EINVAL;
}

/* libliftoff works on a duplicate of the descriptor. */
static int is_device(int fd) {
    struct stat a, b;
    int ours = __atomic_load_n(&device, __ATOMIC_ACQUIRE);
    if (fd < 0 || ours < 0) return 0;
    return fd == ours || (fstat(fd, &a) == 0 && fstat(ours, &b) == 0 && a.st_ino == b.st_ino && a.st_dev == b.st_dev);
}

EXPORT int ioctl(int fd, unsigned long request, ...) {
    static int (*next)(int, unsigned long, ...);
    va_list args;
    va_start(args, request);
    void *arg = va_arg(args, void *);
    va_end(args);
    if (_IOC_TYPE(request) != DRM_IOCTL_BASE || !is_device(fd)) {
        if (!next) next = (int (*)(int, unsigned long, ...))dlsym(RTLD_NEXT, "ioctl");
        return next(fd, request, arg);
    }
    pthread_mutex_lock(&lock);
    int r = answer(_IOC_NR(request), arg);
    pthread_mutex_unlock(&lock);
    if (r < 0) errno = -r;
    return r < 0 ? -1 : 0;
}

/* Vulkan and libdrm know the GPU by its render node, the only one there is; the screen is on the other. */
EXPORT int drmGetDeviceFromDevId(dev_t id, uint32_t flags, drmDevicePtr *found) {
    static int (*next)(dev_t, uint32_t, drmDevicePtr *);
    if (!next) next = (int (*)(dev_t, uint32_t, drmDevicePtr *))dlsym(RTLD_NEXT, "drmGetDeviceFromDevId");
    int r = next ? next(id, flags, found) : -ENOSYS;
    if (r == 0 && !((*found)->available_nodes & 1 << DRM_NODE_PRIMARY)) {
        (*found)->nodes[DRM_NODE_PRIMARY] = CARD;
        (*found)->available_nodes |= 1 << DRM_NODE_PRIMARY;
    }
    return r;
}

/* The library is for the program it was given to, not for what that program starts. */
__attribute__((constructor)) static void once(void) {
    const char *list = getenv("LD_PRELOAD");
    if (!list) return;
    char *rest = malloc(strlen(list) + 1), *to = rest;
    if (!rest) return;
    while (*list) {
        size_t n = strcspn(list, ": ");
        if (n && !memmem(list, n, "libddkms.so", 11)) {
            if (to != rest) *to++ = ':';
            memcpy(to, list, n);
            to += n;
        }
        list += n;
        while (*list == ':' || *list == ' ') list++;
    }
    *to = 0;
    if (*rest) setenv("LD_PRELOAD", rest, 1);
    else unsetenv("LD_PRELOAD");
    free(rest);
}
