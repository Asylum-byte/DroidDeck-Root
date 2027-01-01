# Mods

The **Mods** tab, under **More** by default, gathers DroidDeck's mod sources. It took the place of the Nexus Mods tab:
a layout that had Nexus Mods on the bar, under More or hidden puts Mods in the same place. The chips at the top pick a
section:

- **Nexus Mods** browses Nexus Mods for your installed games and installs mods into them. See [Nexus Mods](nexus-mods.md).
  A build without a registered Nexus Mods OAuth client has no Nexus Mods section.
- **Jackify** installs and opens Jackify, which installs Wabbajack modlists. See [Jackify](jackify.md).
- **GameBanana**, **Thunderstore**, **ModWorkshop** and **Modrinth** browse those sites and download mod files.
- **CurseForge** explains where CurseForge is used and why the tab does not browse it.
- Sites you add yourself with **+ Add a mod site** follow, one chip each. See [Your own mod sites](#your-own-mod-sites).
- **Settings** sets the download folder and whether NSFW mods and sites show. See [Settings](#settings).

The built-in sections always come first, as they are; the sites you add come after them.

![The Mods tab on its GameBanana section](images/mods-tab.png)

## Browsing a site

Each site section lists your installed games, from Steam or a store, that the site has, the most recently played first.
Games are matched by name: the same name, or one name inside the other when both are at least 8 letters long, preferring a
site name that ends the installed name, so "The Elder Scrolls V: Skyrim Special Edition" finds GameBanana's "Skyrim
Special Edition" and not "The Elder Scrolls V: Skyrim". A numbered sequel is another game in either direction, also
with a subtitle: "Dark Souls" does not match "Dark Souls III" or "Dark Souls II: Scholar of the First Sin", and "Borderlands
3" does not match "Borderlands". Games with different numbers are different games too: "Dark Souls III" does not match
"Dark Souls II", and "Sid Meier's Civilization VI" does not match "Civilization V". When the site cannot be reached, the
section says so, has **Try again**, and asks again when DroidDeck comes back to the screen; it does not ask on a timer.
That also happens when some of your games were found and others could not be looked up. Modrinth covers only
Minecraft: Java Edition, so its chips are kinds of content instead: **Mods**, **Modpacks**, **Resource packs** and
**Shaders**.

**+ Find a game**, after the game chips (or under the note when none of your games is on the site), searches the site's
games by name, so a game you have not installed can be browsed too. GameBanana is asked with its game search;
Thunderstore's community list and ModWorkshop's game list are searched on the device. A game you pick joins the chips
until DroidDeck restarts. Modrinth has no games to find.

Mods are listed in the order picked under the game chips: **Most downloaded**, the default, **Newest** or **Recently
updated**. A search uses the site's own search; GameBanana's lists its best matches first whatever is picked, and the
section says so. Opening a mod lists its files with **Download**, and **Open on** the site. When the files cannot be
fetched, the page says so and has **Try again**. A mod's page keeps the game it was opened for, also when that game
leaves your library while the page is open, so its downloads still go to that game's folder.

| Site | Games | What the section uses |
|---|---|---|
| [GameBanana](https://gamebanana.com) | Many, with most mods for anime and arcade games | `apiv11`: game search, `Mod/Index`, `Util/Search/Results`, `Mod/<id>/ProfilePage` |
| [Thunderstore](https://thunderstore.io) | Unity games such as Lethal Company, Valheim, Risk of Rain 2 and R.E.P.O. | the community list, the paged listing and `experimental/package` |
| [ModWorkshop](https://modworkshop.net) | PAYDAY 2 and 3, Borderlands, Project Zomboid, Subnautica and more | `games`, `games/<id>/mods`, `mods/<id>/files` |
| [Modrinth](https://modrinth.com) | Minecraft: Java Edition | `v2/search`, `v2/project/<id>`, `v2/project/<id>/version`, `v2/projects`, `v2/versions` |

None of them needs an API key or a sign-in to browse or download. Every request sends the user agent
`DroidDeck/<version> (+https://github.com/Droid-Deck/DroidDeck)`; Modrinth requires one that names the app.

- GameBanana: a mod GameBanana itself hides at first (its `_sInitialVisibility` is not `show`) is listed only with
  **Show NSFW mods and sites** on. Rated mods that are listed are marked **Rated on GameBanana**. Only files that passed GameBanana's
  file analysis and virus scan get **Download**; others open the site. A download is checked against GameBanana's MD5.
  The order is `_sSort`: `Generic_MostDownloaded`, none for newest (GameBanana's own default), or
  `Generic_LatestUpdated`. A mod's page shows its description (`_sText`) under **About**, without the HTML.
- Thunderstore: its listing leaves out packages marked NSFW unless asked for them (the `nsfw` parameter of
  `api/cyberstorm/listing` is false unless sent). The section asks only with **Show NSFW mods and sites** on, and marks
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
- Modrinth: the newest 10 versions are offered, each with its Minecraft versions and loaders. A download is checked
  against Modrinth's SHA-1. The API allows 300 requests a minute. The order is `index`: `downloads`, `newest` or
  `updated`. When a project has more than one loader, or more than one Minecraft release, **Loader** and **Minecraft
  version** chips ask for only the versions for that one (`loaders`, `game_versions`); the release chips are the
  project's newest 8, without snapshots. Each version names the projects it requires under **Needs**, looked up in
  `v2/projects`; a requirement Modrinth gives only as a version is looked up in `v2/versions` first. When those names
  cannot be looked up, the files are still offered, and **Needs** shows Modrinth's ids.

## Where downloads go

Files are saved to `Download/DroidDeck/Mods/<site>/<game>/`, or to `<site>/<game>/` in the folder picked in
[Settings](#settings). Saving takes All files access; the section offers **Allow** when it is missing and checks again
when DroidDeck comes back from Android's settings. A download is written to a hidden `.droiddeck-download.part` file in
that folder and gets its name only once it is complete and, where the site gives a hash (GameBanana MD5, Modrinth
SHA-1), that hash matches. Thunderstore and ModWorkshop files have none to check. A name already taken gets a number,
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

After a download from GameBanana, ModWorkshop or one of your own sites, the row above the list offers **Install** for a
zip, 7z or rar archive. It uses the Nexus Mods section's installer:

- The game is the installed game the file was downloaded for. A file from one of your own sites, for a game you
  browse with **Find a game**, or for a game you have installed more than once (from two stores), goes into a game you
  pick from your installed games that have a game folder. **Install** waits while the game's Nexus Mods entry is looked
  up, so a second tap starts no second install. Going to another section meanwhile does not stop it: the install goes
  on, and its result is there when you come back.
- DroidDeck asks Nexus Mods which of its games that is, without signing in, and lays the files out by that game's rules
  where the installer has them: the Data folder and plugin list of Bethesda games, the Mods folder of SMAPI for Stardew
  Valley, and the choices of a FOMOD installer. A game Nexus Mods does not list, or one without rules, gets the
  archive's files at the top of the game folder, after folders that only wrap the mod are taken off. When Nexus Mods
  cannot be reached, nothing is installed and the row says so.
- Each install is a layer of the game's record, as a Nexus Mods install is, so removing it puts back what it replaced.
  **Settings** lists what was installed from the mod sites under **Installed from mod sites**, each with **Remove**. The
  Nexus Mods section lists them under the game too, marked with the site and without **Open**.
- Installing a file of the same name from the same mod again replaces the earlier install. The name is the file's name
  on its site, so a download saved as `mod (2).zip` beside an earlier `mod.zip` still replaces the install of `mod.zip`.
  On your own sites, the mod is the page the file was offered on, so two pages that both offer `mod.zip` are two mods;
  a file offered without a page belongs to its own address.
- Above the list of mods and above a site's page, **Install**, the game list and the installer's progress and FOMOD
  choices scroll in at most 40% of the screen's height. The choices and **Cancel** of an install that waits for them
  stay there, and in **Settings**, while other files download.

## Settings

The **Settings** chip, last in the row, holds the tab's settings. Settings search finds them as "Mods settings".

- **Download folder**: **Change** picks a folder in DroidDeck's folder picker, on internal storage or an SD card, and
  **Use the default** goes back to `Download/DroidDeck/Mods`.
- **Show NSFW mods and sites**, off by default. Off, each site's own default holds: Nexus Mods leaves out adult mods,
  GameBanana mods it hides at first are not listed, Thunderstore is not asked for NSFW packages, and NSFW sites you added
  have no chip. On, they are listed and marked with the site's rating, and **+ Add a mod site** offers
  **Add an NSFW site**. It is the same switch as the Nexus Mods section's **Show adult mods**.
- **Sites you added**, each with **Edit** and **Remove** (tap twice). While the switch is off, NSFW sites are left out
  and counted.

**Install** follows the Nexus Mods section's rules and adds none of its own. Thunderstore and Modrinth have no
**Install**: Thunderstore packages are laid out for r2modman, which puts `plugins/` under `BepInEx/plugins/<package>`,
and most of those games need the BepInEx loader in the game folder and, for a Windows game, `winhttp` set to native in
its Proton prefix; Minecraft content needs a launcher with the right loader. GameBanana's mods for HoYoverse games need
XXMI, which **Install** does not set up.

## CurseForge

The game page's **Addons** tab already installs and opens the official CurseForge app for World of Warcraft addons. The
CurseForge API that other apps use needs a key Overwolf issues after reviewing an application. Its terms say the key
"is non-transferable and may not be shared with any third party", which a key in an open-source APK would break, and
forbid saving or caching data from the API. Each mod author can also turn off third-party distribution. Browsing
CurseForge from the tab would need DroidDeck's maintainers to apply for their own key.

## Your own mod sites

**+ Add a mod site** adds a site the tab has no section for. Enter a name and an address (`https://` is added when the
address has none, and `http://` becomes `https://`, because DroidDeck allows plain http only to the device itself), then
**Add**. The site gets its own chip, and its section shows
the site in a web view with **Home**, **Reload**, **Open in browser**, **Edit** and **Remove** (tap twice). **Back**,
and Android's back action, go back a page while the site has one to go back to.

- You sign in on the site itself, and the sign-in lasts as it would in a browser. Where Android System WebView has
  profiles (`WebViewFeature.MULTI_PROFILE`), each site keeps its cookies and stored data in a profile of its own,
  `mods-site-<id>`, apart from DroidDeck's store sign-ins and your other sites, and **Remove** deletes that profile, which
  signs you out. Android keeps a profile DroidDeck opened since it started until DroidDeck restarts, so for a site whose
  page you opened, **Remove** deletes the profile's cookies and stored data at once, and the profile itself the first
  time the Mods tab loads after DroidDeck restarts. Without profiles, the sites share the web view's cookies: **Remove**
  expires each cookie the site's home page is sent, at every path from `/` to the home page's, for the host and for
  each domain above it, where a site can keep a sign-in for all its subdomains, and deletes the data the site stored.
  It does the same for each address the site had before an **Edit**, except one another of your sites is now at, whose
  sign-in and data are that site's. Of the host and the domains above it, one that another of your sites is under is
  left alone (for the host, only cookies kept for the host alone are expired), so removing a site does not sign you out
  of a site beside or under it; a sign-in kept there, or for another path of the site, can stay.
- **Edit** changes the name and the address. The site keeps its sign-in; an NSFW site stays NSFW and a known NSFW
  address makes it one; an address another of your sites has is refused, and so is an NSFW address while the switch is
  off. Downloads after a new name go to the new name's folder, and files already saved stay where they are.
- A file the site offers for download is saved to `<name>/` in the download folder, through the same download row as
  the other sections. It is sent with the web view's user agent and, for each address on the way, only the cookies the
  web view holds for that address. A file server on another domain gets none of the site's cookies; one under the
  site's own domain gets any cookie the site set for the whole domain, as a browser would send it.
- A download the page builds itself (a `blob:` or `data:` address) cannot be saved this way; the section says so and
  **Open in browser** is the way to get it.
- Only `http` and `https` pages open in the section. Links to other schemes, such as `intent:` or `market:`, do nothing.
- Sites are kept in the app's preferences (`mod_sites`) as a name, an address and whether the site is NSFW, with the
  ids of removed sites whose profile is still to be deleted.

### NSFW sites

Sites with adult content are added on their own page. With **Show NSFW mods and sites** on, **+ Add a mod site** shows
**Add an NSFW site**, and that page has one example under **For example**: [LoversLab](https://www.loverslab.com), whose
files need an account. A file page says to sign in to download, and its download link answers 403 without one. Its
[terms](https://www.loverslab.com/terms/) say members must be 18 or older. It has no public API, so a section like
GameBanana's is not possible, and nothing is added until you add it.

An NSFW site's chip shows only while the switch is on. LoversLab's address counts as NSFW whichever page it is typed on,
and so does any site already saved from the NSFW page; with the switch off, the main page says so and does not add it.
A site you saved from the main page becomes NSFW if you add it again from the NSFW page.

## Sites not included

- [mod.io](https://mod.io): its mods install from inside the games that build it in, and its API needs a key per
  developer and mod.io's branding.
- [ModDB](https://www.moddb.com): no API.
- Steam Workshop: Steam already downloads Workshop items.

## Credits and licences

- Mods belong to their authors, and each site's listings, pictures and files belong to that site and its uploaders. The
  tab only shows what the sites' public APIs return and downloads files from the sites themselves.
- [GameBanana](https://gamebanana.com)'s `apiv11` routes, fields and file checks follow the notes of
  [zxc](https://gitlab.com/Arcsay/zxc) (GPL-3.0), an Android app that browses and installs GameBanana mods.
- [Thunderstore](https://thunderstore.io/api/docs/), [ModWorkshop](https://api.modworkshop.net) and
  [Modrinth](https://docs.modrinth.com/api/) document their APIs; ModWorkshop's use here follows its
  [API rules](https://modworkshop.net/document/api-rules).
- Thunderstore's NSFW default and how it reads a dependency (`PackageReference.parse` and its name and version rules),
  and ModWorkshop's file page size, were read from their own source,
  [Thunderstore](https://github.com/thunderstore-io/Thunderstore) and [ModWorkshop](https://github.com/ModWorkShop/site),
  both AGPL-3.0.
- The CurseForge facts come from CurseForge's [3rd Party API terms](https://support.curseforge.com/support/solutions/articles/9000207405-curseforge-3rd-party-api-terms-and-conditions)
  and [Project Distribution Toggle](https://support.curseforge.com/support/solutions/articles/9000207877-project-distribution-toggle) articles.
- The LoversLab facts come from its [terms](https://www.loverslab.com/terms/), [guidelines](https://www.loverslab.com/guidelines/)
  and [robots.txt](https://www.loverslab.com/robots.txt), and from opening a file page without an account, in December 2026.
  Sites you add belong to their owners, and their terms apply when you use them.
- The web view sends Chrome's user agent with the same code as DroidDeck's store sign-ins (`StoreLoginActivity`).
- [Jackify](https://github.com/Omni-guides/Jackify) is by Omni-guides (GPL-3.0-or-later) and installs
  [Wabbajack](https://github.com/wabbajack-tools/wabbajack) (GPL-3.0) modlists. DroidDeck downloads it from Jackify's
  GitHub releases at install time and ships no copy.

## Not tested yet

None of this has run on a device. Open points:

- How well name matching finds games whose Steam name differs from the site's.
- ModWorkshop pictures load from `storage.modworkshop.net/mods/images/thumbnail_<file>`, the address its own mod pages
  use. Its API documentation does not name it.
- A download folder on an SD card: saving there and renaming the finished file.
- Your own sites: signing in, downloads that need a sign-in (LoversLab's included), typing into the page with the
  on-screen and bottom-screen keyboards, and moving around the page with a controller.
- Which Android System WebView versions on the handheld have profiles, and that **Remove** signs out on them.
- **Show in Files** in DroidDeck's file manager, on internal storage and on an SD card.
- **Install** with real archives from GameBanana and ModWorkshop, a FOMOD archive's choices shown in the Mods tab, and
  **Remove** from **Installed from mod sites**.
- **With dependencies** on a Thunderstore mod with a long chain of packages, and the free-space check on a full card.
- Thunderstore's community list and ModWorkshop's game list are fetched in full the first time each section opens or
  **Find a game** searches it.
  GameBanana has thousands of games, so it is searched once for each installed game, and the answers are kept only until
  DroidDeck closes.
