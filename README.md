# Listy

Todo lists and plain text notes, one Markdown file each, all in one folder (`~/Listy`). View, create, edit, rename and
delete them from the command line, the KDE Plasma desktop, a browser, Windows and Android, and use the lists in Home
Assistant. The files are the source of truth: what a file is, its title and its content are all in the file, so you can
also edit, add or remove files by hand.

| Part | Path | What it is |
|---|---|---|
| CLI | `listy.py` | `listy lists`, `listy new list\|dated\|note TITLE`, `listy -l NAME add [-s SECTION]/done N/rm N/move N SECTION/section TITLE/clear/rename/trash`; also the code the web server and the widget share |
| Plasma widget | `plasmoid/` | Plasma 6 applet `io.github.listy`, shows one list or note from the local folder or a listy-web server; click its title to switch or add one |
| Web page | `listy-web.py`, `web/` | PWA served on one address you choose (e.g. a Tailscale IP), systemd unit `listy-web.service` |
| Home Assistant | `ha/custom_components/listy` | to-do entities synced through the web API |
| Windows app | `windows/` | "Listy": Tauri app, one desktop window per list, through the web API |
| Android app | `android/` | "Listy": Kotlin app + home-screen widgets (one list per widget), through the web API |

## File format

```markdown
---
type: list                                ← list, dated (a list whose items have dates), note or secret (encrypted note)
order: 1                                  ← position among the others (optional)
---
# Title
## Section
- [ ] task
- [x] done task
- [ ] Change water filter @10.10.2026+6w    ← start date + offset (w = weeks, d = days)
```

The header is written by the apps. A file without one works too: with checkboxes it is a list, otherwise a note. The file
name is the list's id and stays the same when the title changes. Deleted lists and notes are moved to `.trash` in the folder.

**Dated lists** are for things that come due some time after you start them (maintenance, follow-ups, anything with a
waiting period). Their add form asks for a start date and a number of weeks. Items are coloured grey before the date,
green for 7 days after it, yellow the next 7 and red after that, and are displayed sorted by due date.

**Sections**: a `##` heading starts a section of a list; the part above the first heading is its main section, shown
with the list's title. New items go to the end of the main section unless a section is chosen, so apps without a section
picker (Plasma widget, Windows app, Home Assistant) never add to the last heading by accident. The Android app picks the
section above its add box, moves an item from its long-press dialog, renames or deletes a section by long-pressing its
heading (its items join the section above), and has "New section" at the end of the list. The web page has a section
picker in the add form (shown once a list has sections) and "New section…" in the list's Edit form. CLI:
`listy add -s SECTION TEXT`, `listy move N SECTION` (`-` = main section), `listy section TITLE`.

**Notes** are plain text, shown exactly as written. If a note changed elsewhere while you were editing it, the first save
says so instead of overwriting it.

**Encrypted notes** are made and read in the Android app and on the web page, with a password asked for every time: the note
locks again when you leave the app or page, open another tab, or (web) after 5 minutes without use. The phone or browser
encrypts the text (`web/secret.js`: browsers offer their own encryption only to https pages), so the server, its backups and the network only see
`listy-secret-1.<iterations>.<salt>.<iv>.<ciphertext>` (base64url; AES-256-GCM, key = PBKDF2-HMAC-SHA256 of the password, the
first three fields as additional data). The title is not encrypted. A forgotten password can't be recovered. They are not in
`/api/lists`, so widgets, Home Assistant and the other apps never show them.

## Languages

Every client is in English, or in Polish when the system (or browser) language is Polish. Adding a language means
adding one translation per client; nothing else changes:

| Client | Picks the language from | Translations |
|---|---|---|
| Web page | browser languages | `STRINGS` in `web/index.html` |
| Windows app | Windows display language (`LISTY_LANG=pl`/`en` overrides it) | `windows/ui/i18n.js` + `tr()` in `windows/src-tauri/src/i18n.rs` |
| Android app | system language, or per app on Android 13+ (Settings → Apps → Listy → Language) | `android/app/src/main/res/values-xx/strings.xml` + `res/xml/locales_config.xml` |
| Plasma widget | Plasma's language | `plasmoid/translate/xx.po` (gettext); run `plasmoid/translate/build.sh` after editing |
| Home Assistant | HA's language (item descriptions) | `_span` / `_start_line` in `ha/custom_components/listy/todo.py` |

Dates are always shown as `dd.mm.yyyy`, the same as in the files.

## Install

```bash
ln -s "$PWD/listy.py" ~/.local/bin/listy               # CLI
kpackagetool6 -t Plasma/Applet -i plasmoid             # widget (-u to upgrade); ships its own listy.py
sudo ./install.sh                                      # web page service
```

The widget shows the first list; click its title to pick another or to make a new one. To use the lists of another
computer (e.g. over Tailscale), right-click → Configure and set its **listy-web server** (e.g. `http://myserver:8770`);
it shows "offline" and the last list read-only when the server can't be reached.

Web page settings live in `~/.config/listy/web.json` (all optional):

```json
{
  "host": "100.64.0.10",
  "port": 8770,
  "allowed_hosts": ["myserver"],
  "dir": "~/Listy"
}
```

`allowed_hosts` are the names you open the page by (also matched as `<name>.<tailnet>.ts.net`).

Up to version 1.8 every list was named in this file (`lists`, `dated`) and notes had their own folder (`notes_dir`).
`install.sh` runs `listy migrate`, which moves those files into the folder, adds their headers and leaves links at the
lists' old places. Update the Plasma widget before that: older ones only know single files.

HA: copy `ha/custom_components/listy` to `/config/custom_components/` and add to `configuration.yaml`:

```yaml
todo:
  - platform: listy
    url: http://<server>:8770
```

Every list becomes a to-do entity; lists made or deleted in another app appear and disappear by themselves. Home Assistant
has no button for a new to-do list, so the integration adds actions: `listy.new_list`, `listy.rename_list` and
`listy.delete_list`.

## Windows app

`windows/` is a small Tauri 2 app (Rust + WebView2) that behaves like the Plasma widget on a Windows PC:

- one frameless window per list, kept behind other windows (Win+D hides it; click the tray icon to bring it back)
- drag by the header, resize at the edges; tray menu: show/hide each list, new list or note, lock position, start with
  Windows, server address, quit; the pencil renames or deletes a list or edits a note, the "–" button hides it
- polls the web API every 3 s; when the server can't be reached it shows the last known lists read-only
- settings in `%APPDATA%\io.github.desktoptodo.listy\config.json` (server URL, positions); the first start asks for
  the server URL. The PC must reach listy-web (e.g. over Tailscale), and the name in the URL must be in `allowed_hosts`.

CI builds `Listy_<version>_x64-setup.exe` (per-user installer) and `Listy-portable.exe` (needs WebView2, built into
Windows 10/11). Local build on Windows: `cd windows && npm ci && npm run tauri build`.

## Android app

`android/` is a native Kotlin app (Jetpack Compose + Glance widgets), minimum Android 8:

- the app shows every list as a tab: tap to tick, long-press to edit, delete or move to another section, add at the
  bottom (chips above the box pick the section; dated lists get a start date + weeks form), "Clear done" clears done
  items; long-press a section heading to rename or delete it, "New section" is at the end of the list; it polls every
  3 s while open
- home-screen widget "List": adding one asks which list it shows (change it later with the widget's
  reconfigure/pencil button); tick items, clear done, refresh, "+" opens the app at that list
- widgets refresh after every action, while the app is open, on the refresh button, and every 15 min in the background
  (Android's minimum); offline they show the last lists with an "offline" label
- Galaxy Z Flip cover screen: widget "List (cover screen)" (Settings → Cover screen → Widgets); it starts on the
  first list, tap its title to switch to the next list; on a Flip the app's settings (gear) also have
  "Cover screen": tick which lists and notes are shown there and set their order
- notes are tabs too; at the top, the page icon makes a new list or note, and the pencil edits or deletes the open one
- first start asks for the Listy server URL (the phone must reach it, e.g. over Tailscale; the name must be in `allowed_hosts`)

CI builds `Listy-android.apk`; it is signed with the release key from the repository secrets `LISTY_KEYSTORE_B64`
(base64 PKCS#12, alias `listy`) and `LISTY_KEYSTORE_PASSWORD`, so updates install over the previous version.
Local build: `cd android && ./gradlew assembleRelease` (JDK 17 + Android SDK; set the same variables, with
`LISTY_KEYSTORE` as a file path, to sign).

## Web API

`GET /api/lists` gives everything: `id`, `title`, `type` (`list`/`note`), `dated`, `rev`, `items`, and a note's `text`.
`GET /api/secrets` gives the encrypted notes: `id`, `title`, `type` (`secret`), `rev`, `text` (encrypted); they are made and changed like notes.
Changes are `POST` with header `X-Todo: 1` and a JSON body, and answer with all lists as they are afterwards:

| Path | Body |
|---|---|
| `/api/new` | `{type: "list"/"dated"/"note", title, text}` → also the new `id` |
| `/api/<id>/rename` | `{title, dated}` |
| `/api/<id>/remove` | `{}` (whole list or note, to `.trash`) |
| `/api/<list>/add` | `{text, unique, section}`; `section` = `{line, text}` of a heading item, or `null`/left out for the main section |
| `/api/<list>/toggle`, `delete`, `edit`, `move` | `{line, text}`, for edit also `new`, for move also `section`; `409` if the line changed meanwhile |
| `/api/<list>/section` | `{text}`: new `##` section at the end (`400` "exists" if the name is taken) |
| `/api/<list>/section-rename`, `section-delete` | `{line, text}` of the heading, for rename also `new`; delete keeps the items |
| `/api/<list>/clear` | `{}` (removes done items) |
| `/api/<note>/save` | `{title, text, rev}`; `409` if the note is no longer at `rev` (leave it out to skip the check) |

Dated items carry `due`, `status`
and, with an offset, `start` + `spanN` + `spanUnit` (`w`/`d`) for clients to word in their own language (`dueText`,
`startText`, `span` and `from` are older, Polish-worded fields kept for compatibility).

## CI

GitHub Actions: ruff, unit tests (Python 3.11–3.14), manifest/QML/shell checks, and packaging
(`listy.plasmoid`, HA zip, web tarball as build artifacts; attached to a release when a `v*` tag is pushed).

Run tests locally: `python3 -m unittest discover -s tests`
