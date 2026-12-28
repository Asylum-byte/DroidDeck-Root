# Jackify

[Jackify](https://github.com/Omni-guides/Jackify) installs [Wabbajack](https://www.wabbajack.org) modlists on Linux:
complete mod setups for Skyrim Special Edition, Fallout 4, Fallout New Vegas, Oblivion, Starfield and Enderal. The
**Jackify** section of the [Mods tab](mods.md), under **More** by default, installs it and opens it on the Linux desktop.

## What the section does

- **Install Jackify** adds the newest `Jackify.AppImage` from Jackify's GitHub releases as a user app, the same way
  **Add an app** does from a GitHub repository. It is an x86_64 AppImage, so it runs through FEX.
- **Open Jackify** opens the Linux desktop if no session is running, then runs `droiddeck-jackify start <app folder>`
  through the guest agent. A Steam or game session has to be closed first: Jackify needs the desktop's `steam` command,
  browser and `jackify://` sign-in link handler.
- **Update** and **Remove** work as for other user apps. Removing Jackify leaves installed modlists and downloads alone.

## Steam restarts

Jackify restarts Steam after it adds a modlist's shortcut, with `pkill steam`, `pkill -9 steam`, then `steam -foreground`
(`jackify/backend/services/steam_restart_service.py`). On DroidDeck, `pkill steam` also matches the session's own
`droiddeck-steam-*` helpers. `droiddeck-jackify` therefore starts Jackify with a `pkill` on its `PATH` that, for the
pattern `steam` only, asks the desktop's client to exit through `droiddeck-steam-shim -shutdown` and waits up to 12 s for
`steamwebhelper` to end. Jackify runs each `pkill` with a 15 s timeout, so the guard answers before that. Jackify then
checks `pgrep -f steamwebhelper` itself, and while Steam still runs it calls `pkill -9 steam`, which asks again. Every
other `pkill` call goes to `/usr/bin/pkill`. `steam -foreground` reaches the same shim, which starts the desktop client
again.

Opening Jackify while it is already open starts no second copy. If the runner ends within 5 s (for example when FEX is
missing), the section reports that Jackify couldn't start.

Jackify's output is in `~/.cache/droiddeck/jackify.log`.

## Not tested yet

None of this has run on a device. Open points:

- Whether Jackify finds DroidDeck's ARM64 Proton builds. It looks for `files/bin/wine`, and DroidDeck's builds use
  `files/bin-arm64/wine`.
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
described above is read from its `steam_restart_service.py`. [Wabbajack](https://github.com/wabbajack-tools/wabbajack)
(GPL-3.0) is by the Wabbajack team, and each modlist is its author's. The Community Shaders fix is
[pull request 3002](https://github.com/community-shaders/skyrim-community-shaders/pull/3002) to
[Community Shaders](https://github.com/community-shaders/skyrim-community-shaders).
