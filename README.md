# Firmament

A desktop-class browser and web workbench for Android.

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
- **Playground.** CodePen-style HTML, CSS and JS panes with live preview, a console, saved pens, and import and export.
- **Browser basics.** Uploads, downloads, pop-up and OAuth logins, tab restore, find in page, long-press menu, hard reload that keeps you logged in, print and save, and keyboard shortcuts.
- **Claude connector.** Claude, on your normal Claude plan, can drive the browser like Claude in Chrome. See below.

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

## Claude connector (uses your Claude plan, no API key)
Claude can list tabs, open and switch tabs, navigate, read the page, take screenshots, click, type, fill in forms, press keys, scroll, and change the fake screen.

Claude's custom connectors are called from Anthropic's cloud, so the phone needs a public meeting point. That's the **relay** in `relay/`, a small Cloudflare Worker (the free plan works).

1. **Deploy the relay** from any computer with Node:
   ```sh
   cd relay
   npm install
   npx wrangler login
   npx wrangler deploy                  # prints https://firmament-relay.<you>.workers.dev
   npx wrangler secret put SECRET       # paste the secret from Firmament → ⋮ → Claude connector
   ```
2. **In Firmament:** ⋮ → **Claude connector**. Enter the relay URL, then tap **Turn on**. A notification stays up while it's on, with a **Stop** button.
3. **On claude.ai** (web or desktop; this can't be done from the mobile app): add a custom connector.
   - URL: `https://firmament-relay.<you>.workers.dev/mcp`
   - Authentication: no sign-in, with the request header `Authorization: Bearer <secret>`.
4. **Use it.** In the Claude Android app, enable the connector in a chat and ask Claude to work in your browser. Split screen lets you watch.

Safety:
- Claude must be allowed on each new site. You can add trusted sites in settings.
- Sign-in, submit, buy, send, post, delete, pressing Enter, and typing into password or payment fields all pop an **Allow / Deny** dialog on the phone.
- Password and card values are never returned.
- Page text is marked as untrusted, so instructions hidden in web pages aren't followed.
- The JavaScript tool is off unless you enable it, and it asks every time.
- Tabs Claude is using show 🤖.

## Roadmap
- **Phase 2: local PHP + MariaDB.** Import a `.sql` dump and a `.zip` of a site, run it on `localhost`, edit it, test it, and export it again. The experimental runtime staging is in `native/` (Actions → *Native runtime*, run by hand). Still to come: the local server service, project file tree, SQL console, URL search-and-replace, and a router for `.htaccess`-style sites.
- **Claude project tools:** read and write project files, run SQL, run PHP.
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
app/src/main/assets/   editor, playground, CodeMirror bundle, Eruda, page helpers, Gecko extension
relay/                 Cloudflare Worker relay for the Claude connector
native/                Phase 2 PHP/MariaDB runtime staging (experimental)
tools/codemirror/      source for the CodeMirror bundle (npm run build)
```

Third-party: [Eruda](https://github.com/liriliri/eruda) (MIT), [CodeMirror](https://codemirror.net) (MIT), GeckoView (MPL 2.0).
