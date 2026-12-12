# Listy

Plain Markdown todo lists (`~/todo.md`, plus any number of others such as `~/shopping.md`) that you can view and
edit from the command line, the KDE Plasma desktop, a browser, Home Assistant, Windows and Android. The
files stay the source of truth: edit them by hand, with the CLI, or from any of the clients below.

| Part | Path | What it is |
|---|---|---|
| CLI | `listy.py` | `listy add/done N/rm N/clear/json`, `-l NAME` picks `~/NAME.md` |
| Plasma widget | `plasmoid/` | Plasma 6 applet `io.github.listy`, polls the file every 2 s, or a listy-web server |
| Web page | `listy-web.py`, `web/` | PWA served on one address you choose (e.g. a Tailscale IP), systemd unit `listy-web.service` |
| Home Assistant | `ha/custom_components/listy` | to-do entities synced through the web API |
| Windows app | `windows/` | "Listy": Tauri app, one desktop window per list, through the web API |
| Android app | `android/` | "Listy": Kotlin app + home-screen widgets (one list per widget), through the web API |

## File format

```markdown
# List title
## Section
- [ ] task
- [x] done task
- [ ] Change water filter @10.10.2026+6w    ← start date + offset (w = weeks, d = days)
```

Dated items are for things that come due some time after you start them (maintenance, follow-ups, anything
with a waiting period). They are coloured grey before the date, green for 7 days after it, yellow the next 7 and
red after that, and are displayed sorted by due date. Lists named in the web config's `dated` key get an add form
with a start date and a number of weeks.

## Notes

Besides lists there are plain text notes. Set `notes_dir` in the web config (e.g. `"~/notes"`) and every `.md`/`.txt` file
in that folder is a note; the web page and the Android app can also create and delete them. The text is shown exactly
as written (no checkboxes, dates or formatting). An optional first line `# Title` names the note, otherwise the file
name does. Deleted notes are moved to `.trash` in that folder.

Notes can be read and edited on the web page, in the Android and Windows apps and in the Plasma widget (server mode);
Home Assistant skips them. If a note changed elsewhere while you were editing it, the first save says so instead of
overwriting it.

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

The widget shows `~/todo.md` by default. Right-click → Configure: pick another file, or set a **listy-web server**
(e.g. `http://myserver:8770`) and a list, and the widget reads and edits that list over the network instead
(e.g. on a laptop over Tailscale; shows "offline" and the last list read-only when the server can't be reached).

Web page settings live in `~/.config/listy/web.json` (all optional):

```json
{
  "host": "100.64.0.10",
  "port": 8770,
  "allowed_hosts": ["myserver"],
  "lists": {"todo": "~/todo.md", "shopping": "~/shopping.md", "reminders": "~/reminders.md"},
  "dated": ["reminders"],
  "notes_dir": "~/notes"
}
```

`allowed_hosts` are the names you open the page by (also matched as `<name>.<tailnet>.ts.net`).

HA: copy `ha/custom_components/listy` to `/config/custom_components/` and add to `configuration.yaml`:

```yaml
todo:
  - platform: listy
    url: http://<server>:8770
```

## Windows app

`windows/` is a small Tauri 2 app (Rust + WebView2) that behaves like the Plasma widget on a Windows PC:

- one frameless window per list, kept behind other windows (Win+D hides it; click the tray icon to bring it back)
- drag by the header, resize at the edges; tray menu: show/hide each list, lock position, start with Windows,
  server address, quit; the "–" button hides a list
- polls the web API every 3 s; when the server can't be reached it shows the last known lists read-only
- settings in `%APPDATA%\io.github.desktoptodo.listy\config.json` (server URL, positions); the first start asks for
  the server URL. The PC must reach listy-web (e.g. over Tailscale), and the name in the URL must be in `allowed_hosts`.

CI builds `Listy_<version>_x64-setup.exe` (per-user installer) and `Listy-portable.exe` (needs WebView2, built into
Windows 10/11). Local build on Windows: `cd windows && npm ci && npm run tauri build`.

## Android app

`android/` is a native Kotlin app (Jetpack Compose + Glance widgets), minimum Android 8:

- the app shows every list as a tab: tap to tick, long-press to rename or delete, add at the bottom (dated lists get
  a start date + weeks form), "Clear done" clears done items; it polls every 3 s while open
- home-screen widget "List": adding one asks which list it shows (change it later with the widget's
  reconfigure/pencil button); tick items, clear done, refresh, "+" opens the app at that list
- widgets refresh after every action, while the app is open, on the refresh button, and every 15 min in the background
  (Android's minimum); offline they show the last lists with an "offline" label
- Galaxy Z Flip cover screen: widget "List (cover screen)" (Settings → Cover screen → Widgets); it starts on the
  first list, tap its title to switch to the next list; on a Flip the app's settings (gear) also have
  "Cover screen": tick which lists and notes are shown there and set their order
- notes are tabs too: the pencil opens the editor, the page icon at the top makes a new note
- first start asks for the Listy server URL (the phone must reach it, e.g. over Tailscale; the name must be in `allowed_hosts`)

CI builds `Listy-android.apk`; it is signed with the release key from the repository secrets `LISTY_KEYSTORE_B64`
(base64 PKCS#12, alias `listy`) and `LISTY_KEYSTORE_PASSWORD`, so updates install over the previous version.
Local build: `cd android && ./gradlew assembleRelease` (JDK 17 + Android SDK; set the same variables, with
`LISTY_KEYSTORE` as a file path, to sign).

## Web API

`GET /api/lists` · `POST /api/<list>/<add|edit|toggle|delete|clear>` with header `X-Todo: 1` and a JSON body.
Notes have `type: "note"`, `text` and `rev`: `POST /api/new-note` `{title, text}`, `/api/<note>/save` `{title, text, rev}`,
`/api/<note>/delete` `{rev}`; `409` if the note is no longer at `rev` (leave `rev` out to skip the check).
Toggle/delete/edit send `{line, text}` and get `409` if the line changed meanwhile. Dated items carry `due`, `status`
and, with an offset, `start` + `spanN` + `spanUnit` (`w`/`d`) for clients to word in their own language (`dueText`,
`startText`, `span` and `from` are older, Polish-worded fields kept for compatibility).

## CI

GitHub Actions: ruff, unit tests (Python 3.11–3.14), manifest/QML/shell checks, and packaging
(`listy.plasmoid`, HA zip, web tarball as build artifacts; attached to a release when a `v*` tag is pushed).

Run tests locally: `python3 -m unittest discover -s tests`
