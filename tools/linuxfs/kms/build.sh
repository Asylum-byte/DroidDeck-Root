#!/usr/bin/env bash
# Builds the stand-in display. Run from the repository root; needs the wayland, drm, libinput and libseat headers.
set -euo pipefail
out=${1:?output library}
cc=${CC:-aarch64-linux-gnu-gcc}
here=tools/linuxfs/kms
protocols=app/src/main/cpp/waylandcomp/protocols
gen=$(mktemp -d)
trap 'rm -rf "$gen"' EXIT
code=()
for name in color-management-v1 droiddeck-frame-acquire-v1 droiddeck-refresh-v1 linux-dmabuf-v1 presentation-time \
    single-pixel-buffer-v1 viewporter xdg-shell pointer-constraints-unstable-v1 relative-pointer-unstable-v1; do
    wayland-scanner client-header "$protocols/$name.xml" "$gen/$name-client-protocol.h" 2>/dev/null
    wayland-scanner private-code "$protocols/$name.xml" "$gen/$name.c" 2>/dev/null
    code+=("$gen/$name.c")
done
# The build machine has no arm64 libwayland-client; only its name has to be in the library.
: > "$gen/empty.c"
"$cc" -shared -nostdlib -Wl,-soname,libwayland-client.so.0 "$gen/empty.c" -o "$gen/libwayland-client.so"
"$cc" -shared -fPIC -O2 -Wall -Wextra -Wno-unused-parameter -fvisibility=hidden -pthread \
    -idirafter /usr/include -isystem /usr/include/libdrm -I"$gen" -I"$here" \
    -o "$out" "$here"/*.c "${code[@]}" -Wl,--no-as-needed -L"$gen" -lwayland-client -ldl
"${STRIP:-aarch64-linux-gnu-strip}" --strip-unneeded "$out"
