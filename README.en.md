# DuoLauncher

[简体中文](README.md) | **English**

DuoLauncher is a personal project — a minimalist launcher I crafted in the spirit of the iPhone Duo style: the signature Duo trinity ring status bar and iOS interface elements at its heart, with glass-style surfaces, simple and clean by design. It is shared with everyone who loves this style as much as I do.

Inside you'll find two status-bar styles (iOS & Duo ring, with brand logos and mirrored notification icons; a Root module can unify the lock-screen / shade / in-app status bar), the music capsule, the dock plus a global dock (an edge touch bar that swipes open in any app), the app library and swipe-to-search, global letter-key shortcuts with per-key short/long-press bindings, home-screen widgets, an iOS-style settings redesign with frosted-glass popups, a first-run onboarding wizard, and ongoing battery optimizations.

Hand-tuned for full-keyboard devices such as **Unihertz Titan 2 / Elite**; set it as your default home screen to get started.

> The screenshots use the Smartisan OS icon pack.

[![GitHub Release](https://img.shields.io/github/v/release/d3ja7u/DuoLauncher?label=github)](https://github.com/d3ja7u/DuoLauncher/releases/latest)
[![Gitee Release](https://img.shields.io/badge/gitee-release-c71b36)](https://gitee.com/d3ja7u/DuoLauncher/releases/latest)
[![License](https://img.shields.io/github/license/d3ja7u/DuoLauncher)](LICENSE)

| <img src="screenshots/01-home.jpg" width="100%"> | <img src="screenshots/03-library-categories.jpg" width="100%"> | <img src="screenshots/04-library-list.jpg" width="100%"> | <img src="screenshots/06-search.jpg" width="100%"> |
|:---:|:---:|:---:|:---:|
| Home | App Library (Categories) | App Library (List) | Global Search |
| <img src="screenshots/09-home-bottom-dock.jpg" width="100%"> | <img src="screenshots/16-global-dock.jpg" width="100%"> | <img src="screenshots/02-music-capsule-home.jpg" width="100%"> | <img src="screenshots/05-player-panel.jpg" width="100%"> |
| Dock (Bottom) | Global Dock | Music Capsule (Home) | Music Capsule (In-App) |
| <img src="screenshots/13-system-settings-ios.jpg" width="100%"> | <img src="screenshots/12-system-settings-duo.jpg" width="100%"> | <img src="screenshots/11-notification-shade.jpg" width="100%"> | <img src="screenshots/10-control-center.jpg" width="100%"> |
| Status Bar · iOS Style | Status Bar · Duo Style | Notification Shade | Control Center |
| <img src="screenshots/14-settings-statusbar.jpg" width="100%"> | <img src="screenshots/07-settings.jpg" width="100%"> | <img src="screenshots/15-settings-interaction.jpg" width="100%"> | <img src="screenshots/08-shortcut-keys.jpg" width="100%"> |
| Settings · Status Bar | Settings · Appearance | Settings · Interaction | Shortcut Keys |

> All screenshots were taken on a Unihertz Titan 2 Elite (v2.0.1) and show the Chinese UI. The interface language follows the device or can be changed in Settings → System → Language.

---

## 1. Features

| Feature | Details |
|---|---|
| Glassmorphism | Live-blurred glass for the dock, search pill and settings cards; adjustable blur intensity and light/dark glass |
| Two status-bar styles | **Duo style**: ring battery + signal dots + WiFi + brand logo, all in one; **iOS style**: time on the left, signal / WiFi / battery on the right. Switchable side, 12/24-hour clock; 33 built-in brand logos (Apple, BlackBerry and more) plus custom images |
| System status-bar replacement | With the DuoStatus module (Root + LSP framework), the status bar on the lock screen, notification shade, control center and inside apps is replaced by the Duo / iOS style, with a date readout at the top-left of the lock screen and shade; the module updates itself silently |
| Dock (formerly sidebar) | A vertical column of favorite apps on the right (or left / bottom); fully editable, reorderable, with its own icon scale |
| Global dock | A touch bar on the left or right screen edge; swipe inward to open a glass panel, in any app. Panel content: recent apps / desktop dock / custom apps / mixed. Mount side switchable, tab draggable vertically with adjustable length, hidden on the lock screen, auto-retracted in immersive fullscreen, with periodic micro-shifts against burn-in |
| Music capsule | A status-bar capsule that floats above any app, appearing automatically while music plays and hiding again once it is paused: round cover art + animated spectrum tinted from the cover. Tap to expand a fixed-width playback panel: tap the cover or track title to open the player; it also has favorite, draggable seek bar, previous / pause / next, and a lyrics toggle when the music app supports it. Swipe the capsule sideways to change tracks; long-press to pause and hide it. Tap outside to close; the capsule's size, corner radius, colors and card padding are all adjustable in Settings → Music Capsule |
| App Library | Category cards plus an iOS-style A–Z list; the right-hand index bar supports tap and drag |
| Home-screen widgets | Long-press an empty home area to add system widgets, place, drag and resize them by columns and rows; the picker has a search box to find widgets by name |
| Unified search | Apps + phone contacts + web search in one place; Enter opens the first result, web search opens in the default browser |
| Letter-key shortcuts | Bind letter keys to apps or system actions with separate short-press and long-press bindings. By default keys are only intercepted on the home screen; "Trigger in other apps (long press)" is ON and "(short press)" is OFF by default, so typing in apps stays normal. Yields automatically while you type (WeChat, WeCom, Xianyu and similar are specifically handled); a disabled slot no longer intercepts the keypress, so an app's own shortcuts (e.g. Bilibili F-for-fullscreen) keep working |
| Mirrored notification icons | The desktop status bar can mirror system notification icons, cleared automatically once read or dismissed (requires the DuoStatus LSP module) |
| Notification badges | Unread counts on icons, Apple-style outlined bubbles, 8 colors |
| Gestures | Split swipe-down for notifications / quick settings, swipe right for search, double-tap to sleep |
| Icon packs | Third-party packs (e.g. Smartisan) with per-app manual icon override |
| Lock screen & home wallpaper auto-rotation | Multi-select wallpapers from your album; they rotate on a set interval, and swiping up on the home screen switches to the next one instantly; with "Sync lock screen wallpaper" on, the lock screen and home screen switch together |
| Category management | Automatic grouping by app type, manual per-app override, hide apps |
| **Multilingual UI** | Simplified Chinese, Traditional Chinese, English, Japanese, Korean, Spanish, Bahasa Indonesia, Vietnamese and Turkish; follows the device language automatically, with a manual override in Settings |
| **Built-in user guide** | A page at the bottom of Settings covering home screen, library, search, dock, music capsule, gestures, keys and backup; follows the UI language |
| **Clean start** | A fresh install leaves the home screen grid empty; you decide what goes on it |
| **Settings backup** | Export / import a JSON file covering home layout, dock, folders, categories, icons, language and every other setting |
| **Long-press for the home menu** | Long-press an empty home area for Edit Home Screen / Add App / Add System Widget / Launcher Settings / Change Wallpaper |
| **No bottom icons** | The bottom-left Settings and bottom-right Search icons are gone; Settings opens from long-press, Search from swipe-right on the leftmost page or a dock action |

---

## 2. Usage

### 2.1 Home screen

- **A fresh install starts empty**: no app icons are placed on the home grid (the default dock is still there). To add one, long-press an empty home area → **Add App to Home**, or long-press an app in the App Library. Upgrading an existing setup never clears your icons.
- **Open an app**: tap its icon.
- **Change page**: swipe left or right. By default, swiping right goes back one page; swiping right on the leftmost page opens Search (see Gestures).
- **Move / reorder icons**: long-press and drag; the grid makes room automatically.
- **Edit Home Screen**: long-press an empty home area → **Edit Home Screen**. Icons jiggle and an iOS-style `-` badge appears at their top-left. Tapping `-` offers **Remove from Home Screen / Uninstall / Cancel** — removing from the Home Screen only sends the icon back to the App Library and does **not** uninstall the app. Long-pressing an icon still opens the full menu (change icon / app info / uninstall). Long-press the empty area again and choose Done in the menu to exit edit mode.
- **Home menu** (long-press an empty home area): Edit Home Screen / Add App to Home / Add System Widget / Launcher Settings / Change Wallpaper.
- **No persistent bottom icons**: only the page indicator dots remain at the bottom; Settings opens from the menu above, Search from swipe-right on the leftmost page, or with a Search action added to the dock.

### 2.2 Dock

The former sidebar, now called the dock, with a new bottom position option. A vertical strip of frequently used apps on the right edge. Tap to launch. Spacing tightens automatically as you add icons so it does not crowd the home icons.

- Show / hide: Settings → Dock → **Show dock**. When off, home icons use the full width; the status indicator stays.
- Position: Settings → Dock → Position (Right / Left / Bottom).
- Contents: Settings → Dock → Edit Dock — add apps or action buttons, drag to reorder.
- Size: Settings → Dock → Dock icon size (separate from home icon size).
- Long-press a dock icon: Edit Dock / Remove from Dock / App Info.

### 2.3 Global dock

A touch bar sits on the left or right edge of the screen; swipe inward from the edge to open the glass panel — **usable in any app** (requires the accessibility service).

- Master switch and mount side: Settings → Global Dock → Enable, Mount position (Left / Right).
- Panel content, four choices: Recent apps / Desktop dock / Custom apps / Mixed. Custom apps can be added, removed and reordered; the recent source can be system recents (needs usage access) or launcher-local recents.
- Touch bar: drag it vertically to reposition, adjust its length (48–160dp). Hidden on the lock screen; auto-retracted while the foreground app is in immersive fullscreen and restored on exit; shifts slightly from time to time to prevent burn-in.

### 2.4 App Library

Swipe left from the home screen (or right, if **Reverse swipe direction** is enabled). Two **mutually exclusive** views:

| View | Content | How to switch |
|---|---|---|
| Category cards | 3-column glass cards, each holding apps of one category | Tap the list icon in the top-right, or pull down at the top of the page |
| A–Z list | Full-screen iOS-style grouped list | Tap the grid icon, or pull down at the top of the page |

- In card view, tapping empty space in a card (or its 4th folder slot) opens all apps in that category.
- The A–Z index bar on the right supports **tap and vertical drag**; a large letter bubble appears on hit. It only exists in list view and fades in after the content has scrolled.
- Pull-to-switch only fires when the list is **already at the top**, so scrolling back up from the middle won't trigger it by accident.
- Chinese app names are grouped by **pinyin initial** (爱酱 → A, 哔哩哔哩 → B). Numbers and symbols go to `#`, always last.

### 2.5 Search

Open it by **swiping right on the home screen** (the leftmost page), or with a Search action added to the dock. The swipe gesture can be turned off in Settings → Gestures.

- **Apps**: filters names and package names as you type. With an empty query it shows **Recent** apps — the count is configurable (0 / 5 / 10 / 15 / 20); 0 hides the section.
- **Contacts**: matches names and phone numbers (the Contacts permission is requested on first use). Tap a row to open the contact, tap the phone icon to dial directly.
- **Web search**: a "Search with Baidu / Bing / Google" row at the bottom. Tapping it — or pressing Enter when no app or contact matches — opens the **system default browser**; there is no embedded web view.
- **Enter = first result**: pressing Search / Enter on the keyboard opens the first result in order (app → contact → web search).
- **Search settings**: the gear in the top-right of the search page, or Settings → Search, controls the recent count, search engine and contact toggle; the search bar and the whole search page can be turned off in Settings → Search. Both edit the same state.
- To close: **swipe left**, **swipe up**, or press **Back**. The IME is explicitly hidden on close, so no keyboard toolbar is left behind on the home screen.

### 2.6 Letter-key shortcuts

Bind apps or system actions to letter keys with **separate short-press and long-press bindings**; they work in any app (requires the accessibility service). Settings → Shortcut Keys → Letter shortcuts.

- Defaults: "Trigger in other apps (short press)" OFF, "(long press)" ON — short-pressing a letter in apps types normally, long-pressing fires the shortcut; both switches live in Settings → Shortcut Keys.
- Shortcuts yield while you type: focus in an input field, or typing in WeChat / WeCom / Xianyu and similar apps, never triggers a shortcut.
- Turning either switch off makes that key home-screen-only and stops intercepting it, so keypresses pass through to the foreground app (e.g. an app's own F-for-fullscreen shortcut works again).
- Letter keys already taken by system shortcuts are marked in orange; tap through to the system shortcut settings to clear them. Launcher bindings and system bindings coexist.

### 2.7 Gestures

| Gesture | Action | Notes |
|---|---|---|
| Swipe left / right | Change page | App Library sits at the far right (or far left) |
| **Swipe right (leftmost page)** | Open Search | On other pages it still goes back one page |
| **Swipe down · left half** | Notifications | Fires after ≥ 96dp of accumulated travel |
| **Swipe down · right half** | Quick Settings | The half where the gesture starts decides which panel opens |
| **Double-tap empty area** | Sleep | Requires the accessibility service |
| **Long-press empty area** | Open the home menu | Edit / Add App / Add Widget / Settings / Wallpaper are all here |

> The swipe-down handler only claims vertical drags. It does not interfere with page swipes or icon long-press drags, and short swipes are ignored.

### 2.8 Notification badges

1. Settings → Appearance → Home Screen → Notification badges: grant **Notification access** (`NotificationListenerService`).
2. Enable **Show unread badges** and pick a color (red / pink / orange / green / blue / purple / graphite / black).
3. A number appears on the icon and clears when you open the app.

Counting: most apps count notifications; apps that bundle them (WeChat, QQ) use the notification's own `android.number` value.

### 2.9 App context menu (long-press)

In edit mode or in the App Library, long-press an icon to:

- Add to Home Screen (most useful when the home screen is empty)
- Change Icon (pick manually from the active icon pack)
- App Info (system app details page)
- Uninstall

### 2.10 Home-screen widgets

Long-press an empty home area → **Add System Widget**: type a name in the search box to find it quickly, tap to drop it on the home screen. Long-press a widget to move it, resize it (by columns and rows) or remove it. App icons inside widgets open the corresponding app directly.

---

## 3. Settings

Settings is organized into four tabs — **Appearance / Status Bar / Interaction / System** — each holding several groups:

| Tab | Group | Main items |
|---|---|---|
| Appearance | Home Screen | Icon grid, status bar and page dots, swipe direction and layout lock, batch add / remove, App Library and notification badges |
| Appearance | Dock | Show dock, position (right / left / bottom), edit dock, icon size and glass |
| Appearance | Icons & Wallpaper | Transparent icons, icon pack, glass blur intensity, wallpaper rotation |
| Status Bar | In-App Status Bar | Status bar style (Duo / iOS) and display inside apps |
| Status Bar | System Status Bar | Replace the status bar on the lock screen, notification shade and control center (needs Root + DuoStatus module) |
| Status Bar | Desktop Status Bar | Clock, mirrored notification icons, logo position (stacked above time / left of time), layout and spacing |
| Status Bar | Module Environment | DuoStatus module installation and runtime status, silent auto-update |
| Interaction | Music Capsule | Show capsule, size and colors; gestures live on the Gestures page |
| Interaction | Gestures | Double-tap sleep, swipe-down panels, swipe-right search, capsule gestures |
| Interaction | Shortcut Keys | System shortcuts and letter keys, short / long press, in-app trigger switches (defaults: short-press off, long-press on) |
| Interaction | Search | Search engine, recent count, contacts, search bar / page toggles |
| System | Updates & About | Update checks, backup and restore, privacy and statistics, default launcher, language; user guide / onboarding / sponsor |

Open it by long-pressing an empty home area → Launcher Settings.

### 3.1 Language (Vietnamese and Turkish added)

DuoLauncher ships with **Simplified Chinese**, **Traditional Chinese**, **English**, **Japanese**, **Korean**, **Spanish**, **Bahasa Indonesia**, **Vietnamese** and **Turkish**.

- By default it **follows the device language** — including per-app language set in Android 13+ system settings. Other device locales fall back to Chinese.
- To override: Settings → System → **Language** → choose Follow system / 简体中文 / 繁體中文 / English / 日本語 / 한국어 / Español / Bahasa Indonesia / Tiếng Việt / Türkçe. The change applies immediately and Settings stays open so you can see the result.
- Language names are always shown in their own script (e.g. 繁體中文, 日本語) rather than translated into the current interface language.
- The choice is persisted locally and survives restarts. A manual choice always takes priority over the device language; pick **Follow system** to give control back to the system.
- App labels, category names, dates and weekday names follow the active language. User data you created (folder names, notes) is never translated.

Translations live in `app/src/main/res/values/` (English base), `values-zh/`, `values-zh-rTW/`, `values-ja/`, `values-ko/`, `values-es/`, `values-in/`, `values-vi/` and `values-tr/`. `util/Lang.kt` handles locale switching and exposes `Lang.s()` for string lookups outside composables.

### 3.2 Backup and restore

Settings → **Backup and restore**:

- **Export settings**: opens the system "Save file" dialog. The suggested name is `DuoLauncher-backup-YYYYMMDD-HHmm.json` and you choose where it goes (local storage, cloud drive, another device).
- **Import settings**: pick a previously exported JSON. A summary is shown first (export time, version, counts of home icons / dock items / folders / hidden apps / widgets); only after confirming does it replace the current configuration and restart the launcher.

A backup holds the full local configuration: home layout and order, dock, folders, hidden apps, categories and per-app icon overrides, icon pack, appearance and gestures, badge settings, search settings, UI language, update source and update-check records. It **does not** contain the anonymous statistics ID (kept separately, so importing someone else's backup cannot mix IDs), badge read state, wallpaper images, app data, contacts or accounts. The file is written only to the location you pick — nothing is uploaded, and importing reads only that one file.

Import **replaces everything**; there is no per-item selection, so export your current setup first. When restoring on another device, icons referencing apps that are not installed there are skipped; the rest of the layout is preserved.

---

## 4. Permissions & privacy

| Permission / service | Purpose | Required? |
|---|---|---|
| Notification access | Read unread counts for badges | Only for badges |
| Accessibility (DuoLauncher Sleep Service) | Double-tap to sleep; fallback path for opening system panels; global dock edge touch bar; letter-key shortcuts | Enable for the features you use |
| `EXPAND_STATUS_BAR` | Expand notifications / quick settings | Normal permission, granted at install |
| `QUERY_ALL_PACKAGES` | List and launch installed apps | Required |
| `READ_CONTACTS` | Match phone contacts in search results | Optional, requested on demand |
| `REQUEST_DELETE_PACKAGES` | Uninstall apps | Optional |
| `REQUEST_INSTALL_PACKAGES` | Opens the system installer for in-place updates (requires granting Install unknown apps in system settings) | Optional, only when you tap Download and install |
| `INTERNET` | Update checks, in-place downloads and optional anonymous statistics | Optional; no business requests when both are disabled |
| `BIND_APPWIDGET` | Host home screen widgets | Optional |

Layouts and preferences are stored locally in `SharedPreferences`. There are no accounts and the app never reads or uploads personal content. **The only data that can leave the device is the opt-out anonymous usage statistic** (random ID + version + UI language + Android API level + device model name + report type): you are asked once on first launch, and Settings → System → Updates & About can turn it off at any time, which immediately deletes the local anonymous ID. The model is only a generic model name (e.g. Titan 2 Elite), with no serial / IMEI / Android ID or other unique identifier. See [PRIVACY.md](PRIVACY.md) for details.

---

## 5. Building

Requirements:

- JDK 17
- Android SDK Platform 34 (`compileSdk = 34`)
- Gradle 8.9 (provided by the wrapper)

```bash
git clone https://gitee.com/d3ja7u/DuoLauncher.git   # recommended in China
# or: git clone https://github.com/d3ja7u/DuoLauncher.git
cd DuoLauncher

# Point to your local Android SDK (this file is not committed)
echo "sdk.dir=$HOME/Library/Android/sdk" > local.properties

./gradlew assembleDebug
# Output: app/build/outputs/apk/debug/app-debug.apk

# Distributable build (release variant: R8 + resource shrinking, ~2.1 MB, not debuggable)
./gradlew assembleRelease
# Output: app/build/outputs/apk/release/app-release.apk
```

You can also open the project root in Android Studio (Koala or newer).

**Dependency mirrors**: `settings.gradle.kts` includes Aliyun mirrors for faster builds in mainland China. If you build outside China, remove the `maven { url = uri("https://maven.aliyun.com/...") }` lines and keep `google()` / `mavenCentral()`.

Version matrix:

| Component | Version |
|---|---|
| AGP | 8.5.2 |
| Kotlin | 1.9.24 |
| Compose BOM | 2024.06.00 |
| Gradle | 8.9 |
| compileSdk / targetSdk | 34 |
| minSdk | 28 (Android 9) |

---

## 6. Known limitations

- **Tuned for a square screen**: spacing, status bar position and cutout padding assume 1080×1200 / density 331. It runs on ordinary 20:9 phones, but glass card padding and grid density will need tweaking in `DuoState`.
- **Pinyin grouping** uses `Transliterator("Han-Latin")`; polyphonic characters follow ICU's default reading, so a few names may land in the wrong group.
- **Quick Settings expands in one step**: from Android 16, `expandSettingsPanel()` opens the full tile panel with no intermediate "peek" state. Use the left half of the screen for notifications.
- Signal strength buckets come from `TelephonyManager` / `WifiManager`; some ROMs report full strength at all times.

---

## 7. Changelog

| Version | Changes |
|---|---|
| 2.0.1 | Better global shortcut compatibility for WeChat and select other apps; widget fixes; search box in the widget picker; global status-bar display fixes (status bar occasionally missing in the notification shade / control center, missing date, invisible on light backgrounds, lock-screen overlap) |
| 2.0 | The former sidebar is renamed "Dock" and can now sit at the bottom; new Global Dock: an edge touch bar that swipes into a glass panel, usable in any app; letter-key shortcuts now work globally in any app with per-key short/long-press switches, disabled slots no longer intercept keys, and typing states are yielded automatically; the desktop status bar can mirror system notification icons (with the DuoStatus module), fixing icons lingering after read/clear; status bar replacement now covers the lock screen and notification/control center, with silent module auto-updates; new first-run onboarding and glass icon effect (optional); iOS-style settings redesign with frosted-glass popups; added Vietnamese and Turkish; performance and battery improvements |
| 1.8.1 | Album art flips when the track changes in the music capsule; lyrics toggle and favorite now work with QQ Music; a User Guide is added in Settings, shown in your system language; the lyrics button in the music capsule now uses an icon; missing permissions are guided step by step when enabling the music capsule; improved the earbuds icon in the tri-status badge when headphones are connected |
| 1.8.0 | The music capsule is upgraded to sit in the status bar above any app, showing up automatically while music plays and hiding again once it is paused; swipe the capsule sideways to change tracks, long-press to pause and hide it; added Traditional Chinese, Korean, Spanish and Bahasa Indonesia; improved the sidebar background rendering; improved the tri-status badge; improved smoothness and performance |
| 1.7.2 | Long-press a home screen widget to resize it by columns and rows; new "Sidebar icon spacing" in Settings → Sidebar; fixed the home screen shifting by one page after turning off "Show search page", which left the first page blank, put newly added widgets on the second page and made it impossible to swipe back; fixed widgets not showing after being moved to another home screen page; fixed the "Key settings" entry not showing on some full-keyboard devices |
| 1.7.1 | Fixed the input box still receiving letters after opening an app with a letter shortcut; fixed the home screen stopping between two pages when switching with a trackpad on some devices; letter keys already used by system shortcuts are now marked in orange with a shortcut to clear them in the system settings. Android 17 support, smoother icon and widget moving, faster icon loading and page switching, lower power use |
| 1.7.0 | Desktop letter shortcuts: assign an app or action to a letter key, with separate short-press and long-press bindings; letter shortcuts already configured in the system appear automatically and open the system settings. New "Lock layout". Update checks can use Gitee or GitHub with a configurable interval, and a new version shows a banner at the bottom of the home screen that opens the notes and download. Settings regrouped by category with better large-screen layouts. Smoother icon and widget moving, faster icon loading and page switching, lower power use. Android 17 support |
| 1.6.1 | Tapping the music capsule opens a playback panel with progress dragging, favourite, previous / next and a lyrics entry, while a long press pauses or resumes; the panel can sit at the top, centre or bottom; the status bar clock and tri-status badge can be hidden independently; the search bar or the whole search page can be turned off, and the recent-apps count accepts 0 to hide the section; improved the capsule spectrum and album art loading and switching |
| 1.6.0 | Long-press an empty area of the home screen to add apps or system widgets; icons and widgets can be placed freely, dragged into folders, or dragged to the screen edge to move to an adjacent screen; Manage Categories supports creating, renaming and deleting categories with restore; the App Library can be hidden in Settings; improved display on tablets and other large-screen devices |
| 1.5.16 | Added a "backup sleep method" for double-tap-to-sleep with accessibility or device-admin schemes; improved how the desktop clock and tri-status badge choose black or white icons on dark wallpapers; fixed the backup method failing to enable and the accessibility prompt still appearing when it is enabled |
| 1.5.15 | Further reduced power consumption and optimised overall app performance |
| 1.5.14 | Added a "Sync lock-screen wallpaper" toggle in Settings → Wallpaper; when enabled the lock screen and home wallpaper switch together; improved home-screen scrolling and reduced power use |
| 1.5.13 | Added wallpaper rotation in Settings (pick multiple photos, interval-based, swipe-up to switch) and a "Show battery percentage" toggle for the tri-status badge; the badge now follows headset, hotspot, power-saving and charging state and adapts its colour to the wallpaper; improved wallpaper rendering and network-type labels |
| 1.5.12 | Dual-SIM status badge now uses two rows of signal dots (upper row SIM 1, lower row SIM 2); single-SIM layout unchanged; added a 5G / LTE label switch in Settings; improved the accessibility authorization state for double-tap-to-sleep |
| 1.5.11 | Search now uses native paging like the App Library; batch add / remove home icons (with confirmation) and an auto-add toggle for newly installed apps in Settings; fixed the blank second page with 5+ columns, 5G signal bars and bottom-center alignment |
| 1.5.10 | Fixed the IME toolbar lingering / flickering after leaving Search or the App Library; search fields now use the native EditText; status-bar Wi-Fi dots and cellular bars follow real signal strength; fixed occasional input loss in the library search |
| 1.5.9 | Now Playing capsule (album art + spectrum, tap to open player, long-press to pause) with a Settings toggle; home grid column / row counts, sidebar vertical alignment and glass intensity; frosted backdrop reworked with broad UI polish |
| 1.5.8 | Fixed cloned / multi-user apps (e.g. a second WeChat) not showing up or being searchable |
| 1.5.6 | Opt-out anonymous usage statistics: first-launch notice, Settings toggle / endpoint / View statistics, turning it off deletes the local ID; bundled zero-dependency stats server; privacy policy rewritten in three languages |
| 1.5.5 | In-place updates: download progress, cancel, install-permission guidance, private cache + FileProvider, fallback to download page; Atom fallback now derives the APK link too |
| 1.5.4 | Unified "screen off" wording across the app, docs and release notes (Chinese terminology cleanup) |
| 1.5.3 | Long-press an empty home area opens Settings directly; the bottom-left Settings and bottom-right Search icons can be hidden (long-press / gestures still work) |
| 1.5.2 | Search now covers contacts, the web and recent apps, with Enter opening the first result; iOS-style minus in home edit mode; fresh installs start with an empty home screen; JSON settings backup / restore |
| 1.5.1 | Follow-the-finger search transition; notification badges fixed (persistent notifications excluded, read state persisted); switched to release builds, cutting the APK from 52 MB to ~2 MB |
| 1.5.0 | Multilingual UI: Chinese / English / Japanese, follows the device language, manual override in Settings; this English README |
| 1.4.1 | Solid background for the update-source dialog, long URLs wrap, whitespace stripped on save |
| 1.4.0 | New Updates section: configurable GitHub Releases source, manual / silent auto check, fallback to the official Atom feed |
| 1.3.9 | Automated releases: pushing a tag builds and publishes the APK via GitHub Actions; CI builds share the local debug signature |
| 1.3.8 | "About" version is read from package info |
| 1.3.7 | Search placeholder simplified |
| 1.3.6 | Removed the search close button; swipe left / up / Back still close |
| 1.3.5 | Swipe-left to close search, removed the footer hint |
| 1.3.4 | Swipe right on the home screen opens search (leftmost page only) |
| 1.3.3 | Split swipe-down: left half for notifications, right half for quick settings |
| 1.3.2 | Removed swipe-down search; fixed the IME toolbar lingering after closing search |
| 1.3.1 | App Library split into two exclusive views (cards / A–Z), wider index bar, fixed letter ordering |
| 1.3.0 | iOS-style A–Z list and index bar in the App Library |
| 1.2.x | Glass refinements, notification badges, status bar position, Today page retired |

---

## 8. Downloads and releases

**Don't want to build it?** Grab `DuoLauncher-x.y.z.apk` from [GitHub Releases](https://github.com/d3ja7u/DuoLauncher/releases/latest) or [Gitee Releases](https://gitee.com/d3ja7u/DuoLauncher/releases/latest) (both are kept in sync; pick either one).

Release flow: bump `versionName` / `versionCode` in `app/build.gradle.kts` → commit → tag `v*` → **push source and tags to both GitHub and Gitee**, then create a Release and upload the same APK on each platform. Version numbers, release notes and assets stay identical on both.

```bash
git tag 2.0
git push origin main --tags                                     # Gitee (origin)
git push https://github.com/d3ja7u/DuoLauncher.git main --tags  # GitHub
```

**Signing**: the release APK is built with `assembleRelease` (R8 + resource shrinking, not debuggable) and signed with the local `~/.android/debug.keystore`, the same signature as older versions, so it can be installed over them.

### Checking for updates inside the launcher

Long-press an empty home area → **Launcher Settings** → System tab → **Updates & About**:

| Item | Details |
|---|---|
| Check for updates | Queries the update source immediately; shows current vs latest version, publish date and release notes, with a single **Download and install** button |
| Auto-check for updates | Silently checks when you return to the home screen, throttled to the configured interval (12 / 24 / 48 / 72 hours, 24 by default). When a new version is found, a persistent banner appears at the bottom of the home screen — tap it to read the notes and download; the "×" only dismisses it for this run |
| Update source | Two choices: **Gitee (default)** or GitHub; both servers return the same release info, and Gitee is more stable from China |

**In-place update**: tapping *Download and install* fetches the APK into the app's private cache (`cache/updates/`), shows progress and lets you cancel. The package name is verified before the system installer is opened, where you confirm the install. On first use you must grant the *Install unknown apps* permission — the app opens the system settings page and resumes automatically when you return. Any download or install failure is reported with a reason and can be retried. The APK never goes to shared storage, needs no storage permission, and is shared with the installer only through a temporary FileProvider grant. The system installer still verifies signing certificates, so a differently signed APK cannot replace the app. Nothing is downloaded or installed silently in the background; every step starts with a tap.

The update source offers two choices: **Gitee (default)** and GitHub; both servers return the same release info. The anonymous GitHub API allows only 60 requests per IP per hour — easy to exhaust on a shared campus or carrier NAT. When that happens the launcher automatically cross-falls back to the other official server, and also uses the official GitHub `releases.atom` feed as a last resort (no quota; it lacks the APK size but derives the direct link from the project's fixed `DuoLauncher-<version>.apk` naming rule, so in-place updates still work). Only if both fail does it ask you to check the connection or switch the update source. Only `INTERNET` is required; no login, no token stored on the device.

Versions are compared segment by segment, so `1.3.10` is correctly newer than `1.3.9`.

### Anonymous usage statistics

Only a random anonymous ID, app version, UI language, Android API level, device model name (a generic model such as Titan 2 Elite) and report type are sent — no serial / IMEI / Android ID or other unique identifier, and no personal content. Turn it off any time in Settings → System → Updates & About (which immediately deletes the local ID). See [PRIVACY.md](PRIVACY.md) for details.

---

## 9. License

[GPL v3](LICENSE) © 2026 d3ja7u

This project is licensed under GPL v3: free to use, modify and distribute, as long as derivative works are released under the same license. Commercial use is allowed, but closed-source derivatives are not.

---

## 10. Notes

A personal project that grew out of my own daily use. The code favors "easy to change" over broad device support or unit tests. Issues and ideas are welcome.


---

## 11. Sponsor

Thanks for using DuoLauncher! If you find it handy, feel free to tip — any amount is welcome, and the app stays free either way.

- In-app: Settings → System tab → **Sponsor** at the bottom — a full-screen tip page. Tap *Save QR code and open WeChat* to store the payment QR in your album, then in WeChat use *Scan → Album* and pick `duo_donate_qr` to pay.
- Or scan the QR code below directly:

<p align="center"><img src="docs/donate_qr.png" width="220" alt="WeChat QR code"></p>

Not into tipping? No problem — dropping a ⭐ Star on [GitHub](https://github.com/d3ja7u/DuoLauncher) / [Gitee](https://gitee.com/d3ja7u/DuoLauncher), or recommending DuoLauncher to friends who might like it, supports the project just as much.
