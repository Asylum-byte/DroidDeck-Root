/* The stand-in display's kernel side with a screen that only takes notes. Run with "hdr" for one that shows HDR. */
#include "kms.c"
#include <assert.h>
#include <drm/drm_mode.h>

struct screen screen;
static int can = 1, shows, planes_shown, event_asked;
static uint32_t rate;
static uint64_t user_shown;
static struct hdr hdr_shown;
static struct plane lowest;

int screen_open(void) {
    screen.width = 1920, screen.height = 1080, screen.refresh = 120;
    screen.rates[0] = 60, screen.rates[1] = 90, screen.rates[2] = 120, screen.nrates = 3;
    screen.formats[0].format = DRM_FORMAT_ARGB8888, screen.formats[0].modifiers[0] = 7, screen.formats[0].nmodifiers = 1;
    screen.nformats = 1;
    return 0;
}
struct picture *picture_add(uint32_t id, uint32_t w, uint32_t h, uint32_t format, uint64_t modifier, int n,
                            const int *fds, const uint32_t *offsets, const uint32_t *pitches) {
    (void)w, (void)h, (void)format, (void)modifier, (void)n, (void)fds, (void)offsets, (void)pitches;
    return (struct picture *)(uintptr_t)id;
}
void picture_remove(struct picture *p) { (void)p; }
int screen_can(const struct plane *planes, int n) { return (void)planes, (void)n, can; }
int screen_show(const struct plane *planes, int n, const struct hdr *hdr, int event, uint64_t user) {
    shows++, planes_shown = n, event_asked = event, user_shown = user, hdr_shown = *hdr;
    if (n) lowest = planes[0];
    return 0;
}
void screen_rate(uint32_t refresh) { rate = refresh; }

static int fd;

static uint32_t prop(uint32_t object, const char *name) {
    uint32_t ids[PROPS];
    uint64_t values[PROPS];
    struct drm_mode_obj_get_properties g = {.obj_id = object};
    assert(ioctl(fd, DRM_IOCTL_MODE_OBJ_GETPROPERTIES, &g) == 0 && g.count_props);
    g.props_ptr = (uintptr_t)ids, g.prop_values_ptr = (uintptr_t)values;
    assert(ioctl(fd, DRM_IOCTL_MODE_OBJ_GETPROPERTIES, &g) == 0);
    for (uint32_t i = 0; i < g.count_props; i++) {
        struct drm_mode_get_property p = {.prop_id = ids[i]};
        assert(ioctl(fd, DRM_IOCTL_MODE_GETPROPERTY, &p) == 0);
        if (!strcmp(p.name, name)) return ids[i];
    }
    return 0;
}
static uint64_t value(uint32_t object, const char *name) { return now[object][prop(object, name)]; }

static uint32_t blob(const void *data, uint32_t size) {
    struct drm_mode_create_blob b = {.data = (uintptr_t)data, .length = size};
    assert(ioctl(fd, DRM_IOCTL_MODE_CREATEPROPBLOB, &b) == 0);
    return b.blob_id;
}

struct change {
    uint32_t object;
    const char *name;
    uint64_t value;
};
static int commit(uint32_t flags, uint64_t user, const struct change *c, uint32_t n) {
    uint32_t objects[32], counts[32], ids[32];
    uint64_t values[32];
    for (uint32_t i = 0; i < n; i++) objects[i] = c[i].object, counts[i] = 1, ids[i] = prop(c[i].object, c[i].name), values[i] = c[i].value;
    struct drm_mode_atomic a = {.flags = flags, .count_objs = n, .objs_ptr = (uintptr_t)objects, .count_props_ptr = (uintptr_t)counts,
                                .props_ptr = (uintptr_t)ids, .prop_values_ptr = (uintptr_t)values, .user_data = user};
    return ioctl(fd, DRM_IOCTL_MODE_ATOMIC, &a) ? errno : 0;
}
#define COMMIT(flags, user, ...) commit(flags, user, (struct change[]){__VA_ARGS__}, COUNT(((struct change[]){__VA_ARGS__})))

int main(int argc, char **argv) {
    (void)argv;
    screen.hdr = argc > 1;
    fd = kms_fd();
    assert(fd >= 0 && ioctl(fd, DRM_IOCTL_MODE_ATOMIC, &(struct drm_mode_atomic){0}) == 0);
    shows = 0;

    /* The connector: every rate, the panel's own first, and no size that Steam would put into the display's name */
    struct drm_mode_modeinfo modes[8];
    struct drm_mode_get_connector c = {.connector_id = CONNECTOR, .modes_ptr = (uintptr_t)modes, .count_modes = 8};
    assert(ioctl(fd, DRM_IOCTL_MODE_GETCONNECTOR, &c) == 0);
    assert(c.connection == 1 && c.mm_width == 0 && c.mm_height == 0 && c.count_modes == 3);
    assert(modes[0].vrefresh == 120 && modes[0].type & DRM_MODE_TYPE_PREFERRED && modes[0].hdisplay == 1920 && modes[0].vdisplay == 1080);
    assert(modes[1].vrefresh + modes[2].vrefresh == 150);

    /* The EDID: whole, without a size, and with PQ and BT.2020 only where there is HDR */
    uint8_t edid[256];
    struct drm_mode_get_blob g = {.blob_id = (uint32_t)value(CONNECTOR, "EDID"), .length = sizeof(edid), .data = (uintptr_t)edid};
    assert(ioctl(fd, DRM_IOCTL_MODE_GETPROPBLOB, &g) == 0 && g.length == (screen.hdr ? 256 : 128));
    for (uint32_t block = 0; block < g.length; block += 128) {
        uint8_t sum = 0;
        for (int i = 0; i < 128; i++) sum = (uint8_t)(sum + edid[block + (uint32_t)i]);
        assert(sum == 0);
    }
    assert(edid[21] == 0 && edid[22] == 0 && edid[66] == 0 && edid[67] == 0 && edid[68] == 0);
    assert(edid[126] == (screen.hdr ? 1 : 0));
    assert(!prop(CONNECTOR, "HDR_OUTPUT_METADATA") == !screen.hdr && !prop(CONNECTOR, "Colorspace") == !screen.hdr);

    /* The first picture needs a mode, and says so like the kernel does */
    pictures[0] = (struct picture *)1;
    const uint32_t mode = blob(&modes[1], sizeof(modes[1]));
    const struct change first[] = {
        {CRTC, "MODE_ID", mode}, {CRTC, "ACTIVE", 1}, {CONNECTOR, "CRTC_ID", CRTC}, {PLANE, "CRTC_ID", CRTC}, {PLANE, "FB_ID", FIRST_PICTURE},
        {PLANE, "SRC_W", 1280u << 16}, {PLANE, "SRC_H", 720u << 16}, {PLANE, "CRTC_W", 1920}, {PLANE, "CRTC_H", 1080}, {PLANE, "alpha", 0x7fff}};
    assert(commit(DRM_MODE_PAGE_FLIP_EVENT, 5, first, COUNT(first)) == EINVAL);
    assert(commit(DRM_MODE_ATOMIC_TEST_ONLY | DRM_MODE_ATOMIC_ALLOW_MODESET, 5, first, COUNT(first)) == 0 && shows == 0);
    assert(value(CRTC, "ACTIVE") == 0);
    assert(commit(DRM_MODE_PAGE_FLIP_EVENT | DRM_MODE_ATOMIC_ALLOW_MODESET, 5, first, COUNT(first)) == 0);
    assert(shows == 1 && planes_shown == 1 && event_asked && user_shown == 5 && rate == modes[1].vrefresh && !hdr_shown.on);
    assert(lowest.w == 1920 && lowest.src[2] == 1280u << 16 && lowest.fence == -1 && lowest.alpha > 0.49 && lowest.alpha < 0.51);

    /* One frame at a time: the next one waits for the event of the last */
    assert(COMMIT(DRM_MODE_PAGE_FLIP_EVENT, 6, {PLANE, "CRTC_X", 1}) == EBUSY && value(PLANE, "CRTC_X") == 0);
    kms_flipped(5, 3000004000);
    struct drm_event_vblank e;
    assert(read(fd, &e, sizeof(e)) == sizeof(e) && e.base.type == DRM_EVENT_FLIP_COMPLETE && e.user_data == 5);
    assert(e.tv_sec == 3 && e.tv_usec == 4 && e.crtc_id == CRTC);
    assert(COMMIT(DRM_MODE_PAGE_FLIP_EVENT, 6, {PLANE, "CRTC_X", (uint64_t)-1}) == 0 && lowest.x == -1);
    kms_flipped(6, 1);
    assert(read(fd, &e, sizeof(e)) == sizeof(e));

    /* What the screen refuses fails a test, which is how a program finds out that it has to draw the picture itself */
    can = 0;
    assert(COMMIT(DRM_MODE_ATOMIC_TEST_ONLY, 0, {PLANE, "CRTC_X", 0}) == EINVAL);
    can = 1;
    assert(COMMIT(DRM_MODE_ATOMIC_TEST_ONLY, 0, {PLANE, "CRTC_X", 0}) == 0);
    assert(COMMIT(0, 0, {PLANE + 1, "FB_ID", FIRST_PICTURE}) == EINVAL); /* a picture without a CRTC */
    assert(COMMIT(0, 0, {PLANE, "FB_ID", FIRST_PICTURE + 1}) == ENOENT);
    assert(COMMIT(0, 0, {PLANE, "type", OVERLAY}) == EINVAL); /* read only */

    if (screen.hdr) {
        struct hdr_output_metadata m = {.hdmi_metadata_type1 = {.eotf = 2, .max_display_mastering_luminance = 800, .max_cll = 700}};
        assert(COMMIT(0, 0, {CONNECTOR, "HDR_OUTPUT_METADATA", blob(&m, sizeof(m))}) == 0);
        assert(hdr_shown.on && hdr_shown.max_luminance == 800 && hdr_shown.max_cll == 700);
        assert(COMMIT(0, 0, {CONNECTOR, "HDR_OUTPUT_METADATA", 0}) == 0 && !hdr_shown.on);
    }
    puts("ok");
    return 0;
}
