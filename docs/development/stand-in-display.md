# Gamescope on a stand-in display

`DD_GAMESCOPE_BACKEND=drm` runs gamescope with its own DRM backend, the one it uses on a Steam Deck, instead of its Wayland backend. Android gives its screen to no app's Linux programs, so the display that backend opens is ours: `libddkms.so`, preloaded into gamescope only. It answers as `/dev/dri/card0`, and as the seat and the input devices. The default is still the Wayland backend.

```sh
tools/droiddeckctl env set DD_GAMESCOPE_BACKEND=drm   # for the next session
tools/droiddeckctl start steam
```

## Why

Gamescope's Wayland backend is made for a window on a desktop. Being the whole screen, following the panel's refresh rate, HDR and separate planes needed about 30 of our patches. The DRM backend has all of that, is what Valve tests, and asks for a display through a small interface that the kernel documents.

## The parts

| File | What it does |
|---|---|
| `tools/linuxfs/kms/kms.c` | The kernel's side: one connector, one CRTC, 6 planes, atomic commits, an EDID, page flip events on a socket |
| `tools/linuxfs/kms/screen.c` | Shows the planes: a fullscreen window of the app's compositor, and a subsurface for each plane above it |
| `tools/linuxfs/kms/input.c` | The parts of libseat and libinput that gamescope calls, fed from the compositor's `wl_seat` |

The app's compositor then handles the window like any other. A picture that covers the screen goes to Android's display as it is, without a copy.

## What to know before changing it

- **A plane without alpha declares itself opaque.** The compositor blends everything else, and gamescope's lowest plane carries alpha that means nothing.
- **Arrangements can be refused.** Android may be unable to show a set of planes without a copy. Presentation feedback says so through the standard zero-copy flag, which our compositor sets. After 10 copied frames in a row, `TEST_ONLY` commits with that arrangement fail, and gamescope draws one picture itself, as it does on real hardware. The plane's number is not part of what is remembered: gamescope would only move the layer to another plane.
- **No physical size.** Steam puts the size into the display's name and stores the interface scale under that name. With a size, users would lose the scale they chose.
- **Steam's frame limit is stored per display too**, under a number derived from data that the connector cannot reproduce. A limit chosen on the Wayland backend is not found here. This has to be carried over once before the default can change.
- **Colours.** Gamescope converts the frames that it draws and cannot convert those that it hands over. Patch 0163 keeps the two alike for both backends. Without it, colours become more saturated whenever the cursor or a menu is on the screen.
- **HDR** is offered when the compositor has PQ. The metadata and the colour space gamescope sets become an image description on the surface. Our session has gamescope drive HDR only while an HDR game runs: to see it without one, use `gamescopectl hdr_content_driven 0` and set `GAMESCOPE_DISPLAY_HDR_ENABLED` to 1 on the root window.

## Measurements

Pocket FIT Elite (Adreno 830), 1920x1080 at 120 Hz, 2026-12-31:

| | Wayland backend | Stand-in display |
|---|---|---|
| Steam ready, 5 alternating starts | 8.7–9.5 s | 8.7–9.2 s |
| Windward, frame limit 120 | 120.0 fps, 1200 of 1200 frames without a copy | 120.1 fps, 1201 of 1201 |
| Windward with Steam's performance overlay | not measured | 120.1 fps, 1141 of 1201 |
| Processor in Windward, in 1/1000 of a core | gamescope 28, app 26 | gamescope 41, app 26 |

The 13/1000 of a core more are two threads that wait for the display's events, gamescope's and ours, about 6/1000 each.

Refresh rates follow Steam's limit: 90 → 90 Hz, 45 → 90 Hz, 60 and 30 → 120 Hz.

## Still needed before it can be the default

- The frame limit carried over from the old display.
- More devices: Mali and PowerVR, and kernels that cannot export a buffer's fence.
- The desktop session keeps the Wayland path in any case: KWin runs in its own window there.
