# Jackify

[Jackify](https://github.com/Omni-guides/Jackify) installs [Wabbajack](https://www.wabbajack.org) modlists on Linux:
complete mod setups for Skyrim Special Edition, Fallout 4, Fallout New Vegas, Oblivion, Starfield and Enderal. The
**Jackify** section of the [Mods tab](mods.md), under **More** by default, installs it and opens it on the Linux desktop.

## What the section does

- **Install Jackify** adds the newest `Jackify.AppImage` from Jackify's GitHub releases as a user app, the same way
  **Add an app** does from a GitHub repository. It is an x86_64 AppImage, so it runs through FEX.
- **Open Jackify** opens the Linux desktop if no session is running, or brings back the desktop running behind
  DroidDeck, then runs `droiddeck-jackify start <app folder>` through the guest agent. A Steam or game session has to be
  closed first: Jackify needs the desktop's `steam` command, browser and `jackify://` sign-in link handler. While
  DroidDeck is installing or removing the runtime or a desktop app, or a Steam download keeps a session from starting,
  it says why and opens no desktop, and Open ends at once, whether DroidDeck's front end or the session screen turns it
  down. So does cancelling an Open that waits for a Proton install, by button, tap or Back, or starting something else
  while it waits. When an earlier desktop ended and its screen is still open, Open closes that screen first, as the
  launcher does for its own sessions. Jackify starts only in the desktop Open brought back, or the one its own request
  started (the request is named in the intent and kept with the session it starts): if that desktop is closed or
  cancelled first, or another session starts instead, Open says so, and a desktop started another way gets no Jackify.
  That is checked again as the request is handed to the guest agent, so a session that takes the desktop's place at
  that moment runs nothing.
- **Update** and **Remove** work as for other user apps. Removing Jackify leaves installed modlists and downloads alone.
- When no Proton Jackify can use is installed, the section says so and offers **Install an x86-64 Proton**, which opens
  Components at Proton. Jackify takes only a Proton with `files/bin/wine` (`wine_utils_proton.py`), in
  `compatibilitytools.d` or a Steam library, and skips one whose `compatibilitytool.vdf` says `"from_oslist" "linux"`.
  DroidDeck's ARM64 builds keep Wine in `files/bin-arm64`, so Jackify does not find them. DroidDeck-Proton x86-64,
  listed there as Anti-Cheat, has `files/bin/wine` and says `"from_oslist" "windows"`, as read from release 11-19.12.
  The section looks again each time it opens and when DroidDeck comes back to the screen.

## Steam restarts

Jackify restarts Steam after it adds a modlist's shortcut, with `pkill steam`, `pkill -9 steam`, then
`steam -foreground` (`jackify/backend/services/steam_restart_service.py`). On DroidDeck, `pkill steam` also matches the
session's own `droiddeck-steam-*` helpers. `droiddeck-jackify` therefore starts Jackify with a `pkill` on its `PATH`
that, for the pattern `steam` only, asks the desktop's client to exit through `droiddeck-steam-shim -shutdown` and waits
up to 12 s for `steamwebhelper` to end. Jackify runs each `pkill` with a 15 s timeout, so the guard answers before that.
Jackify then checks `pgrep -f steamwebhelper` itself, and while Steam still runs it calls `pkill -9 steam`, which asks
again and, if the client is still running after that, sends SIGKILL to the client (`steamrtarm64/steam`, or
`steamrt64/steam` for the x86-64 client) and its `steamwebhelper` processes, found by their command line as
`droiddeck-session` finds them. The signal is read as procps `pkill` takes it, `-<sig>` or `--signal <sig>` by number or
name, as `pkill --help` in procps-ng 4.0.4 lists; the procps source was not read. Every other `pkill` call goes to
`/usr/bin/pkill`. `steam -foreground` reaches the same shim, which starts the desktop client again. Jackify's entry in
the desktop's application menu runs `droiddeck-jackify start` too, so the guard is there however Jackify is opened on
the desktop. An entry written by an older DroidDeck is rewritten when Jackify is updated and when the user apps are
listed, also for a Jackify already on its newest release.

Opening Jackify while it is already open starts no second copy. If the runner ends within 10 s (for example when FEX is
missing), the section reports that Jackify couldn't start.

Jackify's output is in `~/.cache/droiddeck/jackify.log`.

Jackify's AppImage carries its Python packages but not Python, and takes `python3` from the PATH. The packages need 3.10
or later, and the x86-64 system files FEX uses have 3.9, so **Install** also fetches an x86-64 Python 3.12 from
[python-build-standalone](https://github.com/astral-sh/python-build-standalone), a fixed release checked against its
SHA-256, into `/opt/jackify-python`. **Open** fetches it again when it is missing, and removing Jackify removes it.

## Tested and not tested yet

Installing, opening and removing Jackify 0.8.2 works on a RedMagic (Snapdragon 8 Elite Gen 5). Open points:

- Whether Jackify installs a modlist with DroidDeck-Proton x86-64 under FEX. It does not find DroidDeck's ARM64 builds,
  which keep Wine in `files/bin-arm64` (see above).
- Whether the Nexus Mods sign-in link returns to Jackify on the desktop. Jackify can also take the code by hand.
- Jackify finds SD cards under `/run/media`. DroidDeck's card is at `/mnt/droiddeck-sd`, which Jackify will treat as an
  ordinary folder.
- How long `jackify-engine`, which is x86_64 only, takes under FEX.
- Whether the desktop client exits within Jackify's two 12 s windows. If not, Jackify reports that the Steam
  shutdown was incomplete.

Skyrim lists that ship Community Shaders 1.4.8 to 1.9.1 can fail thousands of shaders under Wine with
`X1507: failed to open source file`, because those versions lowercase include paths. Community Shaders 2.0.0 fixed it
([pull request 3002](https://github.com/community-shaders/skyrim-community-shaders/pull/3002)). It is not a DroidDeck
fault.

## Credits and licences

[Jackify](https://github.com/Omni-guides/Jackify) is by Omni-guides and licensed GPL-3.0-or-later; the Steam restart
described above is read from its `steam_restart_service.py`, and its Proton checks from `wine_utils_proton.py`. [Wabbajack](https://github.com/wabbajack-tools/wabbajack)
(GPL-3.0) is by the Wabbajack team, and each modlist is its author's. The Community Shaders fix is
[pull request 3002](https://github.com/community-shaders/skyrim-community-shaders/pull/3002) to
[Community Shaders](https://github.com/community-shaders/skyrim-community-shaders).
