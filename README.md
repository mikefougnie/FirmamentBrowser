<p align="center"><img src="docs/icon-512.png" width="160" alt="Firmament icon"></p>

# Firmament

A desktop-class browser and web developer's toolkit for Android.

**Download:** [latest release](https://github.com/mikefougnie/FirmamentBrowser/releases). In the app, **⋮ → Help & guide** explains every feature.

- **Kali-style ⋮ menu** (multi-level drop-downs with Font Awesome icons on every item) grouped into Browse, Display, Inspect, Code, Local Server, Database, Deploy, Toolbox, AI Assistant, and Settings & Help. It uses a **KDE Breeze** theme that follows the system (Breeze Dark / Breeze Light).
- **Startpage** is the default home page and search engine (changeable).
- **Fake screens.** Make any site believe it's on a 15″ 2K laptop, a 4K monitor, a MacBook, or a custom size and scaling. View it **scaled** to fit your phone, or **scrolled** at 100% and pan around.
- **Real tabs, separate logins.** A visible tab strip. Each tab can have its own login session (`+🔒`), so different accounts can sit side by side.
- **Two engines.** Blink (Chromium) or Gecko (Firefox) per tab, with Chrome, Edge, Brave, Vivaldi and Firefox identities. "Open in installed browser" hands a page to any real browser on the phone.
- **Developer tools.**
  - View the source exactly as the server sent it (Precise mode).
  - Edit any file in a code editor, then apply it **live** to the running page, **pin** it as an override, or preview it.
  - Eruda inspector.
  - Element picker that sends HTML and its CSS to the playground.
- **No clipboard limits.** Big text never goes through Android's clipboard. It uses an in-app scratchpad and real files (open, save, share as file).
- **Blank page.** Paste or open code, give it a pretend URL, and preview it in a real tab.
- **Playground.** CodePen-style HTML (or **PHP**), CSS, JS and **SQL** panes with live preview, a console, saved pens, and import and export. PHP pens run on the local server against a `playground` database.
- **Database engines.** Local MariaDB (MySQL-compatible; MySQL 8 dumps are fixed up automatically on import), local SQLite files, and remote MySQL/MariaDB servers, chosen from one picker like the browser engine.
- **Deploy.** Upload a project, only its changed files, or any files from the phone to your server over SFTP, FTPS or FTP.
- **Toolbox.** An HTTP/REST client (not limited by CORS), JSON, Base64, URL, JWT, hashes, a regex tester, timestamps, colors, UUIDs and passwords, text diff, a case converter, CSS units, and lorem ipsum.
- **File pickers everywhere.** Import sites from a zip, a folder or loose files; import `.sql` and `.sqlite` files; pick files into any project folder or the playground.
- **SQL Editor.** phpMyAdmin-style:
  - **Databases and tables:** browse with paging, sorting and filters; edit, insert and delete rows; view structure and indexes.
  - **SQL:** an editor with table and column autocomplete (Ctrl+Enter runs), query history, and CSV export.
  - **Database management:** import and export `.sql`, create and drop databases and tables, and manage users.
- **Browser basics.** Uploads, downloads, pop-up and OAuth logins, tab restore, find in page, long-press menu, hard reload that keeps you logged in, print and save, and keyboard shortcuts.
- **Templates.** A **simple form** sample (PHP + SQL + JS + CSS on one page) and a **Learning forum** (PHP + MySQL: accounts, posts, comments, profiles, pagination, CSRF protection), heavily commented, with its database created automatically. A base to build on.
- **Local PHP + MySQL (MariaDB).** Like XAMPP on the phone:
  - Import a site's `.zip` and your server's `.sql` dump, run it at `http://127.0.0.1:8080`, edit and test it, then export both again.
  - Includes Adminer (a database manager), an SQL console, and a URL search-and-replace that's safe for WordPress data.
- **Claude connector.** Claude, on your normal Claude plan, can drive the browser like Claude in Chrome. It can also build and edit your local projects. See below.

## Install
Each push to `main` builds an APK in **Actions → Build APK → Artifacts → firmament-debug-apk**. Download it on your phone and install it. You'll need to allow installs from your browser or file manager.

Or build it yourself: open the folder in Android Studio, or run `./gradlew assembleDebug`.

Per-tab logins need Android System WebView 123 or newer (update it from the Play Store).

## Fake screen
Menu → **Fake screen** → choose a preset or **Custom…** (panel pixels and OS scaling).

| Mode | What you see |
|---|---|
| **Scaled** | The whole monitor shrunk to fit, letterboxed to its shape. `innerWidth` and `innerHeight` match the monitor. |
| **Scrolled** | 100% zoom. Pan around the full desktop-width page. |

What the page is told about the screen:
- **Layout width:** the page's viewport is set to the monitor's width, so media queries run at that width.
- **JavaScript values:** `screen.*`, `devicePixelRatio`, `maxTouchPoints`, orientation and `matchMedia` pointer/hover all report the monitor.
- **Identity:** the browser's user agent and client hints report a Windows desktop.

**Precise mode** (Blink, experimental) uses the engine's own DevTools Protocol. It adds:
- engine-level screen emulation
- raw source capture
- live stylesheet replacement
- response overrides

## Developer workflow
- **⋮ → Developer → View / edit source.** Pick a file.
  - **Apply live** patches the running page. Stylesheets are replaced in place (Precise mode); scripts run in the page; HTML is rewritten in place, keeping the URL and login.
  - **Override** (Precise mode) serves your version of that URL on every load. **Unpin** removes it.
  - **Preview in tab** renders the edited HTML with its original URL.
- **⋮ → New blank page.** Paste or open code and preview it.
- **Copy all / Paste** in the editor use the scratchpad, which has no size limit. **Save…, Open…, Share** use real files.
- **⋮ → Developer → Pick element → playground.** Tap an element twice and the playground opens with its HTML and matching CSS.

Keyboard shortcuts: Ctrl+T (Shift = new login), Ctrl+W, Ctrl+L, Ctrl+R (Shift = hard), Ctrl+F, Ctrl+U (source), Ctrl+P, Ctrl+S, Ctrl+Tab, Ctrl+1–9, Alt+←/→, F5, F12 (inspector).

## Local PHP + MySQL
Open **⋮ → Developer → Projects (local PHP + MySQL)**.

1. **Get your site in.** Tap **Import site .zip** (a single top-level folder in the zip is removed), or **+ New project**.
2. **Get your database in.** Under **Databases**, tap **Import .sql**. Dumps are streamed in, so size isn't limited, and `.sql.gz` works too.
3. **Point the site at the local database.** Either edit its config to use host `127.0.0.1` (or `localhost`), user `root` and no password, or create the user its config already names under **Database user**.
4. **Fix stored URLs.** If the site stores its own address (WordPress does), use **Search & replace URLs** to change `https://yoursite.com` to `http://127.0.0.1:8080`. It's safe for serialized data.
5. **Open site.** The site opens in a normal Firmament tab, so the fake screen, inspector and source tools all work.
6. **Edit.** **Files** opens the file browser. Tap a file to edit it, then use **Save + reload site** to see the change.
7. **Get it out.** **Export .zip** and **Export .sql** when you're done.

Good to know:
- **Pretty URLs** (WordPress, Laravel and other front-controller sites) work through a router, because PHP's built-in server ignores `.htaccess`. Laravel's `public/` folder is used as the web root automatically.
- **Under the hood:** the current CI runtime is still staged from Termux packages. The F-Droid port is replacing that with pinned Android source builds; see `docs/FDROID_DEPENDENCY_AUDIT.md`.
- **Background:** a notification keeps the server alive and has a **Stop** button.

## Claude connector (uses your Claude plan, no API key)
Claude can work in two areas:
- **Browser:** list tabs, open and switch tabs, navigate, read the page, take screenshots, click, type, fill in forms, press keys, scroll, and change the fake screen.
- **Projects:** list projects, create a project, start and stop the server, list, read, write and delete files, run SQL, run PHP, open the site, and read the logs.

So you can ask things like "build me a PHP guestbook with a MySQL table, then open it and test the form."

Claude's custom connectors are called from Anthropic's cloud, so the phone needs a public meeting point. That's the **relay** in `relay/`, a small Cloudflare Worker (the free plan works).

Setup can be done entirely from a phone:
1. **Cloudflare (free):** copy your Account ID, and create an API token from the *Edit Cloudflare Workers* template.
2. **Firmament:** ⋮ → **Claude connector** → **Copy… → Secret**.
3. **GitHub repo secrets:** add `CLOUDFLARE_API_TOKEN`, `CLOUDFLARE_ACCOUNT_ID` and `RELAY_SECRET`.
4. **Actions → Deploy Claude connector relay → Run workflow.** The run summary shows the relay URL.
5. **Firmament:** paste the relay URL, tap **Turn on**, then **Copy… → Connector URL** (`https://…workers.dev/mcp/<secret>`).
6. **claude.ai** (browser): Settings → Connectors → Add custom connector, and paste that URL.
7. **Claude app:** enable the connector in a chat.

Claude can then build a site, test it, and ship it: `db_export_to_project`, then `deploy_upload` to a server profile you saved in Projects → Deploy (you approve each upload; Claude never sees FTP passwords).

To deploy the relay from a computer instead: `cd relay && npm install && npx wrangler deploy && npx wrangler secret put SECRET`.

Safety:
- Claude must be allowed on each new site. You can add trusted sites in settings.
- Sign-in, submit, buy, send, post, delete, pressing Enter, and typing into password or payment fields all pop an **Allow / Deny** dialog on the phone.
- Password and card values are never returned.
- Page text is marked as untrusted, so instructions hidden in web pages aren't followed.
- The JavaScript tool is off unless you enable it, and it asks every time.
- Project files: Claude asks once per project before writing to it, and asks before every delete.
- SQL that changes data asks every time. `SELECT`, `SHOW`, `DESCRIBE` and `EXPLAIN` don't need approval.
- Running PHP asks every time.
- Uploading to a server asks every time.
- Tabs Claude is using show 🤖.

## Roadmap
- Optional PHP extensions and MariaDB plugins beyond the built-in set.
- A git client for projects.
- Gecko parity: uploads, pop-ups, picker and raw source for Firefox-engine tabs.

## Layout
```
app/src/main/java/com/firmament/browser/
  MainActivity.kt      tabs, menus, uploads/downloads, keyboard, tab restore
  BlinkTab.kt          Chromium engine (WebView + profiles)
  GeckoTab.kt          Firefox engine (GeckoView + contexts)
  FakeScreen.kt        screen presets, page script, monitor frame
  CdpBridge.kt         DevTools Protocol over WebView's local socket (Precise mode)
  TextStore.kt         big-text store + scratchpad (no clipboard limits)
  WebToolActivity.kt   code editor + playground hosts
  McpServer.kt         Claude connector tools
  McpService.kt        relay connection + connector settings
  DevServer.kt         local PHP + MariaDB processes, DB setup, import/export
  Projects.kt          Projects screen + foreground service
app/src/main/assets/   editor, playground, CodeMirror bundle, Eruda, page helpers, Gecko extension
relay/                 Cloudflare Worker relay for the Claude connector
native/                Android native runtime build and staging (F-Droid source-build work in progress)
tools/codemirror/      source for the CodeMirror bundle (npm run build)
```

Libraries for deploy: Apache Commons Net (FTP/FTPS, Apache 2.0) and JSch (SFTP, BSD).

Third-party: [Font Awesome Free](https://fontawesome.com) icons (CC BY 4.0, font under SIL OFL 1.1), [Eruda](https://github.com/liriliri/eruda) (MIT), [CodeMirror](https://codemirror.net) (MIT), GeckoView (MPL 2.0), [Adminer](https://www.adminer.org) (Apache 2.0), [ZXing](https://github.com/zxing-js/library) barcode reader (Apache 2.0), PHP (PHP License) and MariaDB (GPL 2); current CI still stages Termux-built packages while the F-Droid source-build port is in progress. Because MariaDB is GPL, keep this repository's source public if you distribute the APK.

## Licence

Firmament is free software under the GNU General Public License, version 3 (see [LICENSE](LICENSE)). Copyright © 2026 Mike Fougnie. All Firmament features are free and available to every user in every distribution. There are no paid tiers, subscriptions, licence keys, or purchase-based feature gates.

Media Grabber uses [youtubedl-android](https://github.com/junkfood02/youtubedl-android) (GPL-3.0) and yt-dlp (The Unlicense). The Legal page in the app lists all third-party licences.
