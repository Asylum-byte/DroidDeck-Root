# Mods

The **Mods** tab, under **More** by default, gathers DroidDeck's mod sources. It took the place of the Nexus Mods tab:
a layout that had Nexus Mods on the bar, under More or hidden puts Mods in the same place. The chips at the top pick a
section:

- **Nexus Mods** browses Nexus Mods for your installed games and installs mods into them. See [Nexus Mods](nexus-mods.md).
  A build without a registered Nexus Mods OAuth client has no Nexus Mods section.
- **Jackify** installs and opens Jackify, which installs Wabbajack modlists. See [Jackify](jackify.md).
- **GameBanana**, **Thunderstore** and **ModWorkshop** browse those sites and install their mods into your games.
- **Settings** sets the download folder and whether NSFW mods show. See [Settings](#settings).

![The Mods tab on its GameBanana section](images/mods-tab.png)

## Browsing a site

Each site section lists your installed games, from Steam or a store, that the site has, the most recently played first.
Thunderstore knows most of its games by their Steam app id, so a Steam game is looked up by that first. Otherwise games
are matched by name: the same name, or one name inside the other when both are at least 8 letters long, preferring a
site name that ends the installed name, so "The Elder Scrolls V: Skyrim Special Edition" finds GameBanana's "Skyrim
Special Edition" and not "The Elder Scrolls V: Skyrim". A game with a subtitle of its own
is another game too, so "Hollow Knight" does not match "Hollow Knight: Silksong". A numbered sequel is another game in either direction, also
with a subtitle: "Dark Souls" does not match "Dark Souls III" or "Dark Souls II: Scholar of the First Sin", and "Borderlands
3" does not match "Borderlands". Games with different numbers are different games too: "Dark Souls III" does not match
"Dark Souls II", and "Sid Meier's Civilization VI" does not match "Civilization V". When the site cannot be reached, the
section says so, has **Try again**, and asks again when DroidDeck comes back to the screen; it does not ask on a timer.
That also happens when some of your games were found and others could not be looked up.

**+ Find a game**, after the game chips (or under the note when none of your games is on the site), searches the site's
games by name, so a game you have not installed can be browsed too. GameBanana is asked with its game search;
Thunderstore's community list and ModWorkshop's game list are searched on the device. A game you pick joins the chips
until DroidDeck restarts.

Mods are listed in the order picked under the game chips, which scroll away with the list: **Most downloaded**, the default, **Newest** or **Recently
updated**. A search uses the site's own search; GameBanana's lists its best matches first whatever is picked, and the
section says so. Opening a mod lists its files with **Install** and **Download**, and **Open on** the site. When the files cannot be
fetched, the page says so and has **Try again**. A mod's page keeps the game it was opened for, also when that game
leaves your library while the page is open, so its downloads still go to that game's folder.

| Site | Games | What the section uses |
|---|---|---|
| [GameBanana](https://gamebanana.com) | Many, with most mods for anime and arcade games | `apiv11`: game search, `Mod/Index`, `Util/Search/Results`, `Mod/<id>/ProfilePage` |
| [Thunderstore](https://thunderstore.io) | Unity games such as Lethal Company, Valheim, Risk of Rain 2 and R.E.P.O. | the community list, the paged listing and `experimental/package` |
| [ModWorkshop](https://modworkshop.net) | PAYDAY 2 and 3, Borderlands, Project Zomboid, Subnautica and more | `games`, `games/<id>/mods`, `mods/<id>/files` |

None of them needs an API key or a sign-in to browse or download. Every request sends the user agent
`DroidDeck/<version> (+https://gitlab.com/droiddeck/DroidDeck)`.

- GameBanana: a mod GameBanana itself hides at first (its `_sInitialVisibility` is not `show`) is listed only with
  **Show NSFW mods** on. Rated mods that are listed are marked **Rated on GameBanana**. Only files that passed GameBanana's
  file analysis and virus scan get **Download**; others open the site. A download is checked against GameBanana's MD5.
  The order is `_sSort`: `Generic_MostDownloaded`, none for newest (GameBanana's own default), or
  `Generic_LatestUpdated`. A mod's page shows its description (`_sText`) under **About**, without the HTML.
- Thunderstore: its listing leaves out packages marked NSFW unless asked for them (the `nsfw` parameter of
  `api/cyberstorm/listing` is false unless sent). The section asks only with **Show NSFW mods** on, and marks
  them **Rated on Thunderstore**. Only the newest version is offered, and the packages it depends on are
  listed under **Needs**. **With dependencies** downloads the file and then each package it needs, and what those need
  in turn, as many as 50, from `experimental/package/<namespace>/<name>/<version>`. Each package comes once: when
  packages name different versions of one, the highest is downloaded, with what that version needs, and the mod you
  picked stays at its own version. When the versions keep changing back and forth, or more than 200 package versions
  would have to be looked up, only the mod is downloaded and the row says why. A package already in the folder is not
  downloaded again. All of them go under the download folder set when you tapped, and none are added when you cancel
  the mod before the list of packages arrives. When the list cannot be read, the row says so beside the mod's own
  result. The order is `ordering`: `most-downloaded`, `newest` or
  `last-updated`. The documented v1 listing returns a game's whole catalogue in one answer (about 340 MB for
  Lethal Company in December 2026), so the section uses the paged listing thunderstore.io's own pages load. That listing
  is not in Thunderstore's API documentation and could change.
- ModWorkshop: its game list, about 70 games, is fetched once. A mod's files come 50 to a page, and every page is read. Its [API rules](https://modworkshop.net/document/api-rules) allow open-source, community-led mod managers
  and downloaders, and ask apps not to spam the API. A mod whose author turned off mod managers, or that has no file on
  the site, opens the site instead. The order is `sort`: `downloads`, `published_at` or `bumped_at`.

## Where downloads go

Files are saved to `Download/DroidDeck/Mods/<site>/<game>/`, or to `<site>/<game>/` in the folder picked in
[Settings](#settings). Saving takes All files access; the section offers **Allow** when it is missing and checks again
when DroidDeck comes back from Android's settings. A download is written to a hidden `.droiddeck-download.part` file in
that folder and gets its name only once it is complete and, where the site gives a hash (GameBanana MD5), that hash matches. Thunderstore and ModWorkshop files have none to check. A name already taken gets a number,
such as `pack (2).zip`, rather than replacing the file.

Before a file downloads, the folder's free space is checked against the file's size where the site gives one, and again
against the size the server sends. A download that would leave less than 64 MB free is not started, and the row says
how large the file is and how much is free.

Downloads wait their turn and run one at a time. The row above the list shows the one running, with **Cancel**, and
how many wait, with **Cancel waiting**. A file's own button turns into **Cancel** while it waits or downloads, and a file
already in line for a folder is not added twice. A download is its address and its folder, so the same file for another
game's folder, such as a package two mods in different games need, is a download of its own. A stopped download leaves no file behind, also when it is stopped while its hash is
checked. Once a file is saved, **Show in Files** opens its folder in DroidDeck's file manager, and **Install** puts an
archive into the game (see below).

## Installing a download

On a GameBanana or ModWorkshop mod's page, **Install** beside a zip, 7z or rar file downloads it and puts it into the
game. A file that is in the game has an **Installed** mark there instead. After a plain **Download**, the row above the list offers **Install** too. Both use the Nexus Mods section's installer:

- The game is the installed game the file was downloaded for. A file for a game you
  browse with **Find a game**, or for a game you have installed more than once (from two stores), goes into a game you
  pick from your installed games that have a game folder. **Install** waits while the game's Nexus Mods entry is looked
  up, so a second tap starts no second install. Going to another section meanwhile does not stop it: the install goes
  on, and its result is there when you come back.
- DroidDeck asks Nexus Mods which of its games that is, without signing in, and lays the files out by that game's rules
  where the installer has them: the Data folder and plugin list of Bethesda games, the Mods folder of SMAPI for Stardew
  Valley, and the choices of a FOMOD installer. Some games are told by their folder or the archive, listed or not:
  - Unreal Engine games get `.pak`, `.utoc` and `.ucas` files in `<project>/Content/Paks/~mods`, and an archive that is
    already laid out from the project keeps its layout. A folder with a `.uplugin` goes in `<project>/Mods`, and `.asi`
    files go in `<project>/Binaries/Win64/plugins`, where ASI loaders look.
  - PAYDAY 2 gets script mods, which have a `mod.txt`, in `mods` and other mods in `assets/mod_overrides`.
  - A mod with a `mod.ini`, as the mod loaders of the PC Sonic games read them, goes in `mods` under its own folder
    name. The game's mod manager turns it on, and the result says so.
- Any other game gets the archive's files at the top of the game folder, after folders that only wrap the mod are taken
  off. A folder the game has itself is not taken for a wrapper. When Nexus Mods cannot be reached, nothing is installed
  and the row says so.
- Each install is a layer of the game's record, as a Nexus Mods install is, so removing it puts back what it replaced.
  **Settings** lists what was installed from the mod sites under **Installed from mod sites**, each with **Remove**, as does the page of the mod. The
  Nexus Mods section lists them under the game too, marked with the site and without **Open**.
- Installing a file of the same name from the same mod again replaces the earlier install. The name is the file's name
  on its site, so a download saved as `mod (2).zip` beside an earlier `mod.zip` still replaces the install of `mod.zip`.
  The record also keeps the file's address, so of several versions with one name only the one in the game is marked.
- The installer's progress and FOMOD choices are at the top of the list and of the mod's page, and scroll with them. The
  choices and **Cancel** of an install that waits for them stay there, and in **Settings**, while other files download.

## Settings

The **Settings** chip, last in the row, holds the tab's settings. Settings search finds them as "Mods settings".

- **Download folder**: **Change** picks a folder in DroidDeck's folder picker, on internal storage or an SD card, and
  **Use the default** goes back to `Download/DroidDeck/Mods`.
- **Show NSFW mods**, off by default. Off, each site's own default holds: Nexus Mods leaves out adult mods,
  GameBanana mods it hides at first are not listed, and Thunderstore is not asked for NSFW packages. On, they
  are listed and marked with the site's rating. It is the same switch as the Nexus Mods section's **Show adult mods**.

## Thunderstore mods

A mod for a game that uses the BepInEx loader, which is most of Thunderstore, has an **Install** group on its page with a
row for each installed copy of the game. **Install** downloads the mod and every package it needs, BepInEx included, and
puts them in the game once all of them are there. Nothing else has to be set up: DroidDeck already has Proton load the
loader when it finds its `doorstop_config.ini` beside the game's program.

- The rules come from Thunderstore's own
  [ecosystem schema](https://thunderstore.io/api/experimental/schema/dev/latest/), the one r2modman uses: which loader a
  game has, the names of its programs, and where each kind of file goes. The loader's files go beside the game's Windows
  program. A package's `plugins`, `patchers`, `core` and `monomod` files go to `BepInEx/<folder>/<author>-<package>`, its
  `config` files to `BepInEx/config`, and loose files to the folder the schema names for their type, or to `plugins`.
- Each package is an install of its own, so **Settings** lists it with **Remove**, and removing one puts back what it
  replaced. A package the game already has at the same or a newer version is left as it is.
- The row shows the installed version and offers **Update** when the site has a newer one. An update, or installing a
  package again, keeps the configuration files as they are in the game.
- Mods that are installed have an **Installed** mark in the list. A removed mod leaves the packages it needed, as other
  mods may use them.
- Games with another loader, such as MelonLoader or Northstar, and packages for a server have only **Download**. So does a
  game whose folder has no Windows program: a Linux build needs a start script this does not set up.
- r2modman and Gale, mod managers for Windows that Thunderstore lists under every game, are left out of the lists.

GameBanana's mods for
HoYoverse games need XXMI, which **Install** does not set up.

## Sites not included

- [CurseForge](https://www.curseforge.com): the API other apps use needs a key Overwolf issues after reviewing an
  application, and its [terms](https://support.curseforge.com/support/solutions/articles/9000207405-curseforge-3rd-party-api-terms-and-conditions)
  do not let the key be shared. For World of Warcraft, the game page's **Addons** tab installs and opens the official
  CurseForge app.
- [Modrinth](https://modrinth.com): all of its content is for Minecraft: Java Edition, which keeps mods in its own
  launcher's folders rather than in a Steam or store game.
- [ModDB](https://www.moddb.com) and [LoversLab](https://www.loverslab.com) have no public API.
- [mod.io](https://mod.io): its mods install from inside the games that build it in, and its API needs a key per
  developer and mod.io's branding.
- Steam Workshop: Steam already downloads Workshop items.

## Credits and licences

- Mods belong to their authors, and each site's listings, pictures and files belong to that site and its uploaders. The
  tab only shows what the sites' public APIs return and downloads files from the sites themselves.
- [GameBanana](https://gamebanana.com)'s `apiv11` routes, fields and file checks follow the notes of
  [zxc](https://gitlab.com/Arcsay/zxc) (GPL-3.0), an Android app that browses and installs GameBanana mods.
- [Thunderstore](https://thunderstore.io/api/docs/) and [ModWorkshop](https://api.modworkshop.net) document their APIs; ModWorkshop's use here follows its
  [API rules](https://modworkshop.net/document/api-rules).
- Thunderstore's NSFW default and how it reads a dependency (`PackageReference.parse` and its name and version rules),
  and ModWorkshop's file page size, were read from their own source,
  [Thunderstore](https://github.com/thunderstore-io/Thunderstore) and [ModWorkshop](https://github.com/ModWorkShop/site),
  both AGPL-3.0.
- [Jackify](https://github.com/Omni-guides/Jackify) is by Omni-guides (GPL-3.0-or-later) and installs
  [Wabbajack](https://github.com/wabbajack-tools/wabbajack) (GPL-3.0) modlists. DroidDeck downloads it from Jackify's
  GitHub releases at install time and ships no copy.
