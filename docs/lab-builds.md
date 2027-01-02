# Lab builds

A Lab build is DroidDeck app code and resources built on the device itself, by the on-device agent
or by hand, and loaded over the installed APK at the next start. Nothing is reinstalled or
re-signed, so a tester on a release build keeps their games, sign-ins and settings while trying a
change.

While a Lab build is active, add-on packs reuse the newest complete copy already installed on the
device, even when the checkout pins another version. This keeps helpers such as proot available
after restarting. If no complete copy exists, the pack uses the checkout's pin.

## How it works

- `tools/agent/dd-lab-build` builds the checkout with Gradle on the device (`processReleaseResources`
  and `mergeDexRelease`), packs the linked resources and dex files into `overlay.apk`, writes
  `overlay.json`, and stages both in the app's `files/lab/next`. It then recompiles the app without
  an app image and restarts DroidDeck. The resource linker uses IDs from the installed APK so
  base and overlay code resolve the same resource names.
- Run by the app's own agent (`DD_AGENT` set), it writes `files/agent/lab-request` instead, and the
  app runs the build in a process of its own, logging to `~/.cache/dd-lab-build.log`; the agent's
  copy follows that log and exits with the build. A turn's processes end with the turn, so a build
  started there would otherwise die when the agent stops or finishes early.
- At start, `LabOverlay` (called from `App.attachBaseContext`) promotes `next` to `active`, checks
  that the build was made for this install, puts its dex files ahead of the APK's, and adds its
  resources through `ResourcesLoader` to the app and every activity. Contexts made from them
  (presentations on the second screen) inherit the loader.
- The watermark shows `LAB | <branch> @ <commit>`. When the app comes back on a new build it posts
  a "Lab build installed" notification, so the restart does not look like a crash.
- A build that is replaced, turned off or refused is kept in `files/lab/builds` (the newest 12).
  Updates lists them under Lab builds: the one in use can be turned off, one built for this
  install can be used again, and any can be deleted.

The build targets the package owning `DD_AGENT_INBOX` when run from the Agent tab.
For a manual build of another package, set `DROIDDECK_PACKAGE`, for example
`DROIDDECK_PACKAGE=com.tencent.ig dd-lab-build`. This also selects the control provider,
Lab storage, and package to restart.

## What a Lab build cannot change

The manifest, native code (`cpp`, `jniLibs`, Rust), Gradle files, `App`, `AppLanguage`, and `LabOverlay` itself:
they are loaded before a Lab build can be, or are not part of it. `dd-lab-build` refuses those
changes; they need a new APK.

## Safety

- A build is only used on the install it was built for: `overlay.json` carries the APK's commit
  (`apkCommit` in `droiddeckctl state`) and the APK's path, which changes with every install and
  update. A build for another install is turned off.
- Two starts in a row that do not reach a resumed activity for 10 seconds turn the build off.
- It needs Android 11 or later (`ResourcesLoader`) and no app image (classes in one load before the
  Lab build). `dd-lab-build` runs `cmd package compile -m verify` before restarting. Android's
  background optimization can bring an app image back (`oat/<isa>/base.art` beside the APK); the
  build is then paused, a notification says so, and Restart in Updates recompiles through the app's
  wireless debugging pairing.
- From Android 14, ART also writes an app image of its own (`cache/oat_primary/<isa>/base.art` in the
  app's data) after a start without an installed one. DroidDeck removes it when it finds one with a
  Lab build in use, pauses the build for that start, and the next start loads it. While a Lab build
  is in use a plain file takes the place of `cache/oat_primary`, so ART cannot write another.

## Setting up a device

From the DroidDeck terminal, in a checkout of this repository:

```sh
tools/agent/setup
```

It installs Claude Code, git, gh, glab and loopback adb, plus the build toolchain: JDK 17, the Android
SDK platform, and Google's x86-64 `aapt2` run under `qemu-user`. The first Lab build compiles the
whole app and takes about 8 minutes on a Snapdragon 865; later ones compile only what changed.
That needs the Kotlin daemon: Kotlin's in-process compiles always redo the whole app. BuildConfig
is given the installed commit, so committing a change does not change it. Setup
does that first build ahead of time with `dd-lab-build --prepare`, which compiles the installed
commit without making a Lab build.
`~/.cache/dd-lab-build.json` reports the stage, the current task, progress in thousandths and the
seconds left, estimated from how long each task took the last time (`~/.cache/dd-lab-build-times`).
`~/.cache/dd-lab-build-base` holds the installed commit the last successful build compiled, so the
Agent tab can offer to prepare again after DroidDeck updates.

## GitLab from the device

DroidDeck is on GitLab. The Agent tab's setup has two optional rows for it, and once the build tools
are in, a DroidDeck source card. Each runs `dd-gitlab` in the userland:

- GitLab (`dd-gitlab login`) installs glab 1.141.0 into `~/.local/bin`, checked against its
  SHA-256, since Ubuntu 26.04's glab 1.53 has no `--web` or `--setup-git-credential-helper`. It then
  runs `glab auth login --hostname gitlab.com --web --setup-git-credential-helper`: the browser opens
  GitLab's page and returns to glab on `localhost`, and git uses glab for gitlab.com from then on.
  Commits get the account's `<id>-<username>@users.noreply.gitlab.com` address unless git already
  has an identity.
- Git remotes (`dd-gitlab remotes`) points `origin` at `droiddeck/DroidDeck`, keeps a GitHub
  `origin` as `github`, adds the account's fork as `fork`, and gives the checkout the GitLab
  account's identity if it has none.
- Installed build shows `apkCommit` (from `droiddeckctl state`) next to `origin/main`. Branch from it
  (`dd-gitlab branch-installed <apkCommit>`) makes `lab/<commit>` in a worktree next to the checkout, where a
  newer branch's commits are cherry-picked for a Lab build.
- Merge request (`dd-gitlab mr`) pushes the newest branch with commits on `origin/main`, other than
  `main` and `lab/*`, to `fork` and runs `glab mr create --web`. That opens GitLab's form; the merge
  request exists only once the user submits it there.
- Remote Control, with Claude Code, runs `claude remote-control` in the checkout so the session
  shows up in the Claude app. It has no terminal, so when it asks to trust the folder or to turn
  Remote Control on, the row says to run it once in DroidDeck's terminal and answer there.
  It is the server the Claude app connects to, so it keeps running, with DroidDeck in the background
  too, until the switch is turned off.

A Lab build carries dex and linked resources, not assets, so a change to `dd-gitlab`
(`app/src/main/assets/agent`) needs an APK. To try one on a Lab build, install the checkout's copy
with `install -m755 tools/agent/dd-gitlab ~/.local/bin/`. An APK that has its own copy puts it back
before each setup step.
