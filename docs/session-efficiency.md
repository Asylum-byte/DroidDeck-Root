# Measuring Steam session efficiency

Use this probe to check whether a change reduces work outside a running game and how many displayed
frames the device delivers per joule at the USB input. Capture requires an ARM64 lab device with
working `su -c`, access to procfs scheduler counters and SurfaceFlinger latency history. The app needs
no extra permissions. Replay needs only Python 3.10 or newer and a saved capture.

The optional kernel counters in `cpu_residency` show how long each CPU frequency policy spent at
its highest listed clock and its time-weighted mean MHz. Two snapshots of `time_in_state` bracket
the meter and include the tail of the display reader. They describe the whole device, including
idle time. A high fraction alone cannot tell you whether firmware forced a high clock. Compare
the policy's minimum and maximum limits separately. Missing, reset or changed tables are omitted.

## Capture

1. [Reserve the device](device-reservations.md) and set `ADB_SERIAL` and `DD_LEASE`.
   Set `DROIDDECK_PACKAGE` for an alternate build as with `droiddeckctl`. The package is
   stored in the trace so replay can identify the launcher without the original environment.
2. Build the probe yourself. The command below uses a Linux NDK host. Choose the corresponding
   host directory and compiler wrapper on macOS or Windows. Capture runs this executable as root.
   Only pass a binary you trust.
3. Start the game using the [agent controls](agent-control.md). On a shared account verify offline
   mode before launching. Verify local focus, scene, effective resolution, quality, HUD contents,
   target rate, panel mode, brightness, power source and temperature. Let the scene stabilize.
4. Get the process leader name from `/proc/<pid>/comm`. Linux may truncate it to 15 bytes.
   The example uses a title screen. Scene and HUD are labels you supply after visually checking.

```sh
"$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android29-clang" \
    -O2 -Wall -Wextra -Werror -Wl,-z,max-page-size=16384 tools/session_meter.c -ldl -o /tmp/session-meter
python3 tools/session_efficiency.py capture /tmp/title-1.json.gz \
    --meter /tmp/session-meter --appid 413150 --game StardewModdingA \
    --scene title --hud off --seconds 30
python3 tools/session_efficiency.py replay /tmp/title-1.json.gz
```

Capture checks the APK commit, active Lab label, session, foreground app, game and candidate surfaces at both
ends. It runs for 8–120 seconds plus setup and final checks. It never launches a game, resets
SurfaceFlinger statistics or changes charging. Release the device after restoring your session
and settings. Guarded preflight and probe commands use `droiddeckctl --new-work-seconds N`
to decline a pending handoff or queued waiter. Admission leaves the expiry unchanged and requires
the declared duration plus 20 seconds for dispatch. Allow time for preflight in addition to
the four minutes needed at probe admission for a 120-second measurement. Before dispatch the
device checks the lease revision, boot, personal policy and remaining time again. Both the host
and the device apply a timeout. Bounded state checks require Android's `content` command and
never fall back to broadcasts. Use only foreground text commands that finish within their budget.
Detached processes can outlive shell timeouts. A valid `reserve --human` token
works for its owner. The probe is unpacked, verified and cleaned up
inside one device command, so a later handoff does not require a second command to delete it.
If the session changes or a handoff prevents final verification, the completed trace is retained
with an endpoint error. Capture and replay suppress display and efficiency results for that trace.
Use a stripped binary if the encoded command exceeds the size limit. Replay reports `lab` as
null for older traces without that field and captures without an active Lab label.

Before capturing, choose a private local directory. On Windows verify its Security permissions
allow access only to your account and trusted administrators or system services. New traces
inherit the directory ACL. The Unix file mode 0600 does not restrict Windows readers. Avoid
shared, synced and source-controlled folders. Use a fresh path per measurement.

A compressed file contains raw scheduler samples, process and
thread names, layer names, sensor values and your labels. Keep it private. Review the JSON summary
before publishing. Local replay performs no ADB calls. A flagged sample exits with status 2 and
withholds the efficiency ratio. Failed setup or incomplete data can also exit with status 2 and
an error message. A completed trace is saved before analysis.

### Interrupted captures

A disconnect or host timeout does not confirm that the device has finished. Do not release
early without checking completion. The controller waits ten seconds beyond the device budget, which
includes room for the three-second kill grace period after timeout. The capture client allows
another fifty seconds for startup and transport.

1. Save the probe identifier and budget printed on stderr. Reconnect to the same device.
   Check ownership with `droiddeckctl reservation`. If ownership has changed, coordinate with
   the current holder before accessing the device. Never touch a successor's work.
2. Under the same lease, use `droiddeckctl adb shell cat /proc/uptime` to establish a fresh
   reservation revision. This invalidates an older dispatch that has not yet checked the lease.
   Check for the probe immediately. An ordinary release does not wait for the meter.
3. Use a privileged shell through `droiddeckctl adb shell` to inspect
   `ps -A -o PID,ARGS` and `ls -ld /dev/ddscan.<id>.*` for the exact identifier.
   Check again after five seconds. Never signal a saved PID. If a personal request prevents
   renewal, do not assume recovery extends the lease. The device enforces the command timeout
   within the original lease. If ownership expires before verification, stop and pass the
   identifier and unverified status to the next authorized operator.
4. The probe requires writable, executable tmpfs at `/dev`. A reboot discards all probe files.
   A forced stop can skip the cleanup trap. For a leftover directory, verify the
   full path, root ownership and private permissions. Check that it is a real directory,
   no process uses it and it contains only the expected files. Remove only the specific
   `meter`, `sample` and `display` files present there and use `rmdir` on that exact directory.
   Never delete by wildcard. Recheck for the identifier before handing off.

## Read the measurements

- **Displayed FPS** uses unique actual presentation times from the middle column of
  `dumpsys SurfaceFlinger --latency`. The probe sends the same dump requests over one Binder
  connection twice per second. If the initial read fails it uses the shell command for the whole
  capture. A failure during capture stops the run. Check the `READER` line in the raw trace and
  use the same method for both runs. Exactly one surface may advance inside the power interval.
  The history must overlap and bracket
  both endpoints. A gap over 500 ms, no advancing surface or a switch between surfaces invalidates
  the frame count. A switch can be normal compositor behavior. Inspect the session log before
  treating a rejected capture as a stall. Very short transient layers can evade endpoint checks.
- **Frame pacing** uses complete intervals between consecutive presentations inside the window.
  `p95_ms` and `p99_ms` give inclusive percentiles in milliseconds. `low_1pct_fps` is 1,000
  divided by the mean duration in milliseconds of the slowest 1% of intervals, rounding the count
  up. On short captures a single interval can determine this number. Compare like scenes and
  report generated frames separately from native rendering.
- **USB input joules** integrate voltage in µV times current in µA at 16 Hz using the actual
  monotonic sample timestamps. The frame window starts at the first power reading and excludes
  the final timestamp. The ratio includes the screens, radio, OS, conversion losses and probe.
  `usb_mj_per_frame` is 1,000 times the integrated joules divided by the displayed frame count.
  Lower is better at matched frame rates and quality. It has the same validity checks as
  `frames_per_usb_j`.
  Verify that the device reports measured input current and voltage in these units. Some devices
  report a negotiated limit or a different scale. A zero battery current reading alone cannot
  establish sensor accuracy. Any nonzero battery current or missing power input blocks the ratio.
- **Sampling sensitivity** shows how much timing alone can affect a slower meter. The four
  values in `usb_w_4hz_by_phase` integrate every fourth sample beginning at offsets 0 through 3,
  using equal counts and actual durations. If a build comparison changes sign across offsets,
  collect longer paired runs. These overlapping estimates are diagnostics. Only the full 16 Hz
  integration contributes to frames per joule.
- **CPU** uses scheduler runtime and dispatch deltas for threads present at both snapshots with
  stable start times. Each thread uses its own elapsed time. Snapshot reads bracket the power
  interval and add a little overhead. Short-lived work can be missed. 100 core percent means
  one busy core. The outside totals exclude the entire game process. Names and thread roles
  identify Steam, audio, the display server and helpers on a best-effort basis. Selected OS
  service totals include unrelated work and stay separate. Unavailable services are omitted.
- **Work per presented frame** divides CPU milliseconds per second and scheduler dispatches
  per second by measured FPS for the game and the rest of the app UID separately. CPU time
  adds across cores and can exceed the frame interval. These estimates require valid display
  history and remain available when a power sensor fails. `game_threads` lists the ten busiest
  game thread names by total CPU time, combining numbered Unity `Job.Worker` threads. `count`
  counts stable threads in each group. The existing `top` list covers individual non-game threads.
  `game_by_dispatch` and `outside_by_dispatch` rank those same groups and individual threads by
  scheduler dispatches per second. Use them to find frequent short runs that fall outside the
  CPU top ten. Dispatches include rescheduling and cannot identify wakeups on their own.
- **Flags** also identify elevated or unavailable thermal status, unknown or changing panel
  conditions, a file-list scan above 1% of a core or media provider work above 5%. These are
  diagnostic filters for steady scenes. Keep the rejected windows to study intermittent costs.

## Compare

Test both builds on one device in A, B, B, A order with independent launches, equal warmup and
equal measurement duration. Match the game build, depots, mods and storage path. Run each HUD
condition separately. Use the same frame target for efficiency and a separate uncapped run for
throughput. Keep menus, gameplay, downloads and compilation in separate groups. Record the total
attempts and reasons for exclusions. Compare changes in each order and divide total accepted
frames by total accepted joules. Check frame tails and controls even if CPU time goes down.
