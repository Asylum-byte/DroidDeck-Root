#pragma once
#include <stdint.h>
#include <stdio.h>
#include <wayland-client.h>

#define HIDDEN __attribute__((visibility("hidden")))
#define EXPORT __attribute__((visibility("default")))
#define COUNT(a) (sizeof(a) / sizeof((a)[0]))
#define SAY(...) fprintf(stderr, "[ddkms] " __VA_ARGS__)

#define CARD "/dev/dri/card0"
#define MAX_PLANES 6
#define MAX_RATES 16
#define MAX_FORMATS 16
#define MAX_MODIFIERS 16

struct picture; /* a framebuffer the program added, with the buffer the compositor knows it by */

struct plane {
    struct picture *picture; /* NULL: the plane is off */
    int zpos;
    int32_t x, y;
    uint32_t w, h;
    uint32_t src[4]; /* 16.16 fixed point: x, y, w, h */
    int fence;       /* a sync_file, -1 for none */
    double alpha;
};

struct hdr {
    int on;
    uint16_t primaries[3][2], white[2]; /* 0.00002 steps, red green blue */
    uint16_t max_luminance, min_luminance, max_cll, max_fall;
};

/* What the compositor said about itself. Fixed once screen_open() returns, but for the rates. */
struct screen {
    uint32_t width, height, refresh;
    uint32_t rates[MAX_RATES];
    int nrates;
    struct {
        uint32_t format;
        uint64_t modifiers[MAX_MODIFIERS];
        int nmodifiers;
    } formats[MAX_FORMATS];
    int nformats;
    int hdr;
};
HIDDEN extern struct screen screen;

/* screen.c: the Android compositor's end */
HIDDEN int screen_open(void);
HIDDEN struct picture *picture_add(uint32_t id, uint32_t w, uint32_t h, uint32_t format, uint64_t modifier, int n,
                                   const int *fds, const uint32_t *offsets, const uint32_t *pitches);
HIDDEN void picture_remove(struct picture *p);
HIDDEN int screen_can(const struct plane *planes, int n);
HIDDEN int screen_show(const struct plane *planes, int n, const struct hdr *hdr, int event, uint64_t user);
HIDDEN void screen_rate(uint32_t refresh);

/* kms.c: what the kernel would send to the program */
HIDDEN void kms_flipped(uint64_t user, uint64_t ns);
HIDDEN void kms_picture_free(uint32_t id, uint64_t ns);
HIDDEN int kms_fd(void);

/* input.c */
HIDDEN void input_seat(struct wl_seat *seat, uint32_t caps);
HIDDEN void input_globals(struct wl_registry *registry, uint32_t name, const char *interface, uint32_t version);
