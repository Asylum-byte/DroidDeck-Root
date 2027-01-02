# Settings file

Settings → Launcher → Your settings exports the settings to a JSON file, imports one, and keeps a copy in
`DroidDeck/settings.json` in shared storage. The copy outlives the app: a new installation that finds it offers to
restore it, as soon as it has all-files access (**Keep a copy of your settings** asks for it).

```json
{
  "format": "droiddeck-settings",
  "version": 1,
  "readableFrom": 1,
  "device": "AYN Thor",
  "app": "0.9.3",
  "savedAt": 1798800000000,
  "install": "",
  "settings": {
    "session": { "animations": true, "backDoubleTapMs": 300 },
    "controller": { "deadZone": 12, "rumble": true }
  },
  "gameEnvironment": { "shared": { "DXVK_HUD": "fps" }, "games": {} }
}
```

Controller layouts are under `controls`, and Xbox cloud streaming settings under `xboxCloud` once they differ from the
defaults.

The file can be edited by hand, the copy too: the app offers to use an edited copy instead of writing over it. Importing
checks all of it before changing anything, then:

- a setting in the file replaces the one on the device, and a setting or controller layout the file does not have
  stays as it is;
- an entry this version does not know, or whose value has the wrong type, is skipped and counted in the dialog;
- settings that only fit one model (`sameDevice`) are skipped on another model;
- the app restarts, because much of it reads its settings once.

`SettingsCatalog` is the list of what travels. Accounts, permissions, folders, added games, installed packages and
diagnostics stay out of it.

## Changing settings

| Change | What to do |
| --- | --- |
| New setting | Add its key to `SettingsCatalog`, or to the lists in `SettingsCatalogTest` when it belongs to the device. The test reads the source of every file that opens an exported preference file, and fails until one of them has the key. It sees keys written as a literal or a constant where they are read, and the helpers of `SessionPrefs`. A key built another way, or a file opened through a new accessor (`ACCESSORS` in the test), needs a look by hand. No new version. |
| Removed setting | Remove it from `SettingsCatalog`. Older files skip it. When it should not be counted as skipped, raise `VERSION` and add a step that calls `SettingsMigrations.drop`. |
| Renamed or moved setting | Raise `SettingsFile.VERSION` and add a `SettingsMigrations` step from the old version that calls `move`. |
| Other type or meaning | Use a new key, raise `VERSION` and add a `move` step that converts the value. A key never changes its type or meaning. |
| Other file layout | Raise `VERSION` and `READABLE_FROM`, with a step that rewrites the old layout. Earlier apps then refuse the file instead of misreading it. |

Each step turns a file of one version into the next one, so a file from any earlier version goes through all the steps
after it. Migrating the stored preferences of an updated app is separate and stays where the setting is read.
