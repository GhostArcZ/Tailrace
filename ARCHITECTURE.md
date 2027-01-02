# Architecture

How Tailrace is built, and why. It describes the app as it is now; for what comes next see
[ROADMAP.md](ROADMAP.md).

Contents: [Overview](#overview) · [Build](#build) · [Project layout](#project-layout) · [Data](#data) ·
[Download engine](#download-engine) · [Background work](#background-work) · [Storage](#storage) ·
[Hash verification](#hash-verification) · [Change link](#change-link) · [Streams](#streams-hls-and-dash) ·
[Torrents](#torrents) · [VPN and proxy](#vpn-and-proxy) · [Browser](#browser) · [Interface](#interface) ·
[Languages](#languages) · [Backups](#backups) · [Testing](#testing)

## Overview

Tailrace is one Android app module written in Kotlin with Jetpack Compose. A singleton
`DownloadEngine` runs every download: files, streaming videos and torrents share one queue, one set of
rules (Wi-Fi only, battery, hours) and one lifecycle. The engine writes to Room, the screens observe
Room, and a small background host keeps the process alive while there is work.

A few rules shape most of the code:

- **Files are written in place.** A download is `<name>.part` in its destination and is renamed at the
  end, so nothing is copied and the free-space check is exact.
- **The database never runs ahead of the disk.** Progress is saved only after the bytes are flushed.
- **The database row is the source of truth.** Changes in settings, network or rows only *trigger* a
  look; the engine then reads the current state again under its lock. Acting on an emitted snapshot
  could restart a download that had just finished.
- **No silent fallback to a direct connection** when a proxy is set.

## Build

Exact versions are in `gradle/libs.versions.toml`. Some choices need a reason:

- **compileSdk 37.1, targetSdk 36.** Compose 1.13 requires the former. `targetSdk` decides runtime
  behaviour and is raised on its own, after testing.
- **Room 2 and Navigation Compose 2**, not Room 3 or Navigation 3. Both are maintained and do what is
  needed. Moving would touch `data/db` and `ui/navigation` only.
- **Material 3 Expressive.** The APIs that are still experimental are used through
  `ui/components/Expressive.kt` and `ui/components/Sheets.kt`, so the opt-ins stay in two files.
- **libtorrent4j's native library is built here**, because the published one is not thread-safe and doesn't load on Android 8. See
  [third_party/libtorrent4j](third_party/libtorrent4j/README.md).
- **APK contents.** Release builds carry `arm64-v8a` and `armeabi-v7a`; debug builds add `x86_64` for
  emulators. `-PperPhoneType` makes one APK for each kind of phone. Those have higher version
  numbers, so who installed one goes on with these.
- **Baseline profile.** `:baselineprofile` records opening the app and using its main screens:
  `./gradlew :app:generateReleaseBaselineProfile` with an emulator running. Uninstall any release build
  first, as the generator installs its own. The result is committed under
  `app/src/release/generated/baselineProfiles`.

## Project layout

```
com.tailrace.app
├── di/              Hilt modules
├── domain/model/    Download, DownloadStatus, Torrent, Settings and other plain models
├── data/
│   ├── db/          Room database, entities, DAOs, migrations
│   ├── settings/    settings in DataStore, permissions for picked folders
│   ├── repository/  what the screens read and call
│   ├── network/     proxy routing, the Browser's relay
│   ├── adblock/     ad blocking over DNS-over-HTTPS
│   └── backup/      export, import and automatic backups
├── engine/
│   ├── http/        link checks, headers, names
│   ├── segment/     splitting a file, handing out ranges
│   ├── hash/        hashing and checking pasted hashes
│   ├── changelink/  rules for swapping a link
│   ├── stream/      HLS and DASH
│   ├── torrent/     libtorrent session, tasks, web links
│   └── android/     the parts of the engine that need Android
├── background/      hosts, notifications, scheduled starts, shortcuts, tile
├── ui/              Compose screens, theme, components, navigation
├── widget/          home-screen widget
└── util/            formatting, opening and sharing files
```

It is a single module, with strict package boundaries. Engine logic that doesn't need Android is plain
Kotlin behind interfaces (`engine/Ports.kt`), so it runs in JVM tests.

**Screens.** Each has a `*Route`, which gets the ViewModel and collects its state, and a stateless
`*Screen(state, onEvent)` that previews and tests can draw. A ViewModel exposes one
`StateFlow<UiState>`, and a `Channel` for one-off effects such as a snackbar. Fake data lives only in
`data/sample/`, previews and tests.

## Data

**Room** (`AppDatabase`) holds downloads, their segments and link history, torrents' web links, browser
history, bookmarks and per-site settings. Schemas are exported to `app/schemas`, and every change of
version has a migration and a test in `MigrationTest`.

- `downloads` has one row per download of any kind (`FILE`, `STREAM`, `TORRENT`). `partLocation` is
  where the unfinished file is, `finalPath` where the finished one is.
- `segments` has the byte ranges of a file and how much of each is written.

**DataStore** holds the settings. Two groups have a store of their own, because neither may end up in a
backup: the proxy with its password, and automatic backups with their key.

**Statuses** (`DownloadStatus`): waiting (`SCHEDULED`, `QUEUED`, and `WAITING_FOR_` network, charger,
battery, hours or VPN), running (`CONNECTING`, `DOWNLOADING`), finishing (`PROCESSING`, `VERIFYING`,
`PUBLISHING`), sharing (`SEEDING`), stopped (`PAUSED`, `FAILED`, `QUARANTINED`) and `COMPLETED`.

## Download engine

### Checking a link

`HttpProber` sends `HEAD`. If the server refuses it or leaves out what is needed, it sends a `GET` for
one byte: a `206` proves that ranges work and gives the size. Every request asks for
`Accept-Encoding: identity`, since compression would hide the size and shift byte ranges.

The link stored is the one the user gave, not where it redirected to: redirect targets are often signed
and expire within minutes.

### Segments

A file whose size is known, on a server that supports ranges, is split into as many segments as there
are connections, each at least 1 MiB. Segments write into one shared `.part` file at their own offsets.
Requests carry `If-Range`, and each `206` must start where it was asked to and name the size the
download began with. Otherwise the file has changed on the server, and the download fails with an offer
to start over.

- **Separate connections.** OkHttp would send all requests to a host down one HTTP/2 connection, so
  eight connections would be one. Transfers use HTTP/1.1, falling back to the usual client for hosts
  that refuse it.
- **Free connections help the slow one** (`FileParts`). A connection that is done takes a range nobody
  has begun, or part of the one that would take longest. One that receives nothing for 5 seconds loses
  what it had left. Ranges only move under a lock, so no byte is written twice or skipped.
- **Servers with a connection limit** (`ConnectionGate`). Connections open a few at a time. A refusal
  while others are being served means "no room", not an error: the limit is lowered, remembered for the
  host for ten minutes, and the segment waits for a free slot. Downloads from one host count together
  (`HostConnections`): one that finds no room because of another waits for it, and learns nothing
  lasting about the host meanwhile. It waits without end only while the server says it is busy, or
  doesn't answer; a 403 that stays is the link's own after about a minute, a 500 after two (the second is
  the minute any error is tried again for).
- **Servers that ignore ranges** after saying they don't are asked for the whole file in one connection,
  as long as nothing was saved yet. After that, a whole file in place of a part means the file changed.

### Saving progress

Every 5 seconds, and on pause, stop and error, the task reads its counters, calls
`channel.force(false)`, and only then writes them to Room. After a crash or a power cut, a few seconds
are downloaded again. A `.part` file that is missing or shorter than the saved progress restarts the
download instead of leaving a hole in it.

### Retries

One schedule per connection (`RetryPolicy`): about a minute of waiting in total, with jitter. Any
progress resets it, and `Retry-After` is honoured up to 30 seconds. The screen says only "Connecting"
meanwhile. A change of network ends the wait at once. Errors that waiting won't fix (401, 403, 404,
410, a changed file, a full disk) fail immediately.

### Queue

`Admission` decides what may run: downloads start in queue order, up to the simultaneous limit, when
their network, battery and time rules allow it. The next status of a finished task is written before
the task leaves the running set, under the same lock, so nothing is started twice.

Speed, progress and time left are all updated by one clock, once a second. The same clock counts how long
each download was really running, for the average speed in Statistics: waiting and pauses aren't in it.

**The speed limit** in Settings is one limit for everything. File downloads share one part of it and each
running torrent has its own, handed out again every second by what each of them used (`SpeedShare`).

## Background work

Android limits what an app may do while it isn't on screen, so the engine runs inside a **host** that
keeps the process alive. There is one host per network requirement, not one per download: the next
queued download starts inside the host that is already running, as a new one often can't be started
from the background.

| Host | Used when |
|---|---|
| `TransferService`, a `dataSync` foreground service | Android allows one to start, usually because the app is visible. It isn't tied to the network, so it survives a drop |
| `TransferJobService`, a user-initiated data transfer job | Android 14 and later, when the service can't be used |
| `TransferWorker`, a WorkManager foreground worker | Android 8 to 13, and whenever neither of the others can start |

- When the system stops the app with downloads under way, it starts the service again with the same intent,
  and they go on. After the user stops the app, they go on when it is opened.
- Android 15 limits `dataSync` services to six hours a day. When that runs out, or after a restart, the
  service is refused and the job or worker takes over.
- WorkManager's job ids are confined to 10,000–20,000, so they can't collide with the transfer jobs.
- The wake lock is held only while the engine is busy, not through a long wait for a network.
- **Scheduled starts** use an exact alarm if the user has allowed it, else an inexact one that still
  fires while the phone sleeps. They are set again whenever the engine starts, as a force stop drops them.
- **Notifications** are posted again only when their content changes; Android limits how often an app may
  update them. While the screen is off, progress is redrawn every 15 seconds; a download that ends or
  stops still shows at once. Cancel opens the app and asks first.

## Storage

`AndroidPartFiles` creates, finishes and removes files.

- **Download and its sub-folders** are written as plain files. Android 8 to 10 needs
  `WRITE_EXTERNAL_STORAGE` for that; without it, the app's own Download folder is used.
- **Folders picked with the system picker** are written through a document's file descriptor. A folder
  that can't do this, such as a cloud folder, fails at once with a reason.
- **All files access** (`MANAGE_EXTERNAL_STORAGE`) is optional, off by default and used for torrents
  only. libtorrent writes by path, so without it a torrent for a picked folder is downloaded into app
  storage and copied when it is done.
- **Finishing** is a rename. The final name is stored first, so a rename cut short is found on the next
  start. Names are claimed one at a time, so two downloads with the same name never share a file.
- **Files the app no longer owns.** After a reinstall, Android hides the files an earlier install saved,
  and deleting one reports nothing. The app tells these apart, asks for the system's consent where
  Android offers it, and says so when a file stays on the device.

- **Apps** (`.apk`) are never installed from here, which would need a permission that app stores and
  users look at twice. Opening one shows a warning and "Show in Files".

## Hash verification

SHA-256, SHA-512, SHA-1, MD5, CRC32 and BLAKE3. A pasted hash is cleaned up (prefixes, `sha256sum` and
BSD lines, grouped digits), and its length picks the algorithm. A 64-digit hash could be SHA-256 or
BLAKE3: the current choice is kept if it is one of them, otherwise SHA-256 is used.

A file that doesn't match is quarantined: it stays a `.part` file until the user deletes it, downloads
it again or keeps it anyway.

## Change link

Replaces an expired or slow link without losing progress. The new link must have the same size and
support ranges. A different `ETag` or date is only a warning, since mirrors often differ. The download
goes on while the new link is checked. Once it is applied, the download is stopped, then the link, its
validators and the status change together, so old segments never resume against the new link. Checking the hash at the end is what really guards against a mirror with
different content.

## Streams (HLS and DASH)

A stream is a playlist of small parts. `StreamTask` downloads them, joins each track and repackages the
result without re-encoding.

- **Reading.** `HlsParser` and `DashParser` turn text into a `StreamPlan`. Live streams, protected ones
  (DRM) and unsupported forms are refused with a message; protection is never worked around. Both parsers
  refuse a manifest that lists an unreasonable amount, since the Browser reads whatever a page asks for.
- **Qualities** are offered only if Android's muxer can save them: H.264, H.265 and, from Android 14,
  AV1 with AAC as MP4; VP8 and VP9 with Opus or Vorbis as WebM.
  A quality without its sound is offered only when no other has any.
- **Formats that change on the way.** An advert may have an initialization part of its own. Every run of
  parts begins with the one it goes with, and the remuxer puts the runs end to end.
- **Keys.** Of several keys for the same parts, one the app can use is enough. A form of encryption it
  doesn't know is refused rather than saved as noise.
- **Expiring links.** The playlist is read again on every start, and when a part is refused midway.
- **How many at once.** As many parts as the download's connections allow, until the server turns some
  away while it serves others (`PartGate`): then they take turns, and one more is tried now and then. Once
  nothing is left to begin, a part that takes far longer than the others is asked for a second time beside
  it, and the first to arrive is kept.
- **Bad answers.** "Not found", an empty part or a web page in place of a part is asked for a few times more
  before it is believed. Android's extractor ends at the first packet of a transport stream that isn't where
  it should be, so only whole packets are joined (`PartContent`).
- **Joining goes on during the download.** A part is deleted only after the bytes it was joined into are
  flushed and recorded. Parts are flushed together once a second, not each by the connection that fetched
  it; until then they have a name (`.new`) that the next start doesn't trust. `LiveMux` also makes the MP4
  as the parts come in, in its destination. That is only a head start: a pause or any doubt empties it, and
  the joined tracks, kept until the download is done, are combined at the end.
- **Remuxing** (`AndroidRemuxer`) uses `MediaExtractor` and `MediaMuxer`. It handles packed AAC frames,
  clocks that start over between parts, and streams whose sound is in a file of its own. A transport
  stream that can't be repackaged is saved as `.ts`. If the extractor silently reads only a small part of
  a file, that counts as a failure and the joined tracks are kept.
- **Breaks.** After an advertisement the clock starts over, and the picture may have other parameter sets.
  Runs that belong together share a `RunClock`, so sound and picture are moved by the same amount. The
  MP4 has one set of sound settings, so it gets those most of the stream has: the show's, not an advert's.
- **Nothing lost at the joins.** The MP4 has every picture and every frame of sound the parts have. Android's
  extractor needs help for that. It takes a jump in the numbers of a transport stream's packets for lost data
  and drops the picture and the sound it is reading, and many servers number each part from 0: so the packets
  are numbered on from part to part, except inside a part or where something really is cut short
  (`PacketNumbers`). A packet that is sent twice counts once. Empty bytes behind a picture would give its time
  to the next, so they are taken away (`PictureEnds`), but only once the next picture shows that it is over:
  the last picture of a part is looked at together with the part behind it. The extractor also drops the last picture and
  sound of a file, because only the next tells it where they end: so an empty start of each is put behind
  every run (`TransportTail`). And it moves whatever is earlier than the first time it sees, often the first
  sound, onto that time: so every run begins with an empty piece of sound that is earlier than all
  (`TransportHead`). Android's MP4 writer ends a picture that starts after the sound too soon, so the last one
  is given that time back (`PictureEnd`), and how much later it starts is then said anew, in the way
  FFmpeg, Chromium and Firefox take (`PictureStart`; VLC is still open). After a break the stream goes on where its last picture or sound is
  over (`TrackEnd`). Only sound that overlaps the sound before it is left out.
- **Subtitles** are saved as one WebVTT file, with each piece's lines at the time the piece plays.
- **Bare sound** (`PackedAudio`). HLS may send AAC or MP3 without a container, each part behind an ID3 tag
  with its start time. Those tags would end the sound early, so only the first is kept; it lines the sound up
  with the picture. Sound in a transport stream of its own is lined up by the times in its packets.
- **Where.** Parts and joined tracks are kept in app storage. The video made during the download is written
  straight to its destination. One combined at the end is made in app storage and then copied, which is
  faster than muxing at full speed into shared storage, unless there is no room for that.

## Torrents

Torrents use [libtorrent](https://libtorrent.org) through libtorrent4j. `TorrentSession` owns the one
session. A `TorrentTask` adds its torrent when it starts, and saves resume data and removes it when it
stops. Resume data and the file list are in `files/torrents/` (`TorrentRecords`); the list of downloads
reads only the latter, never native code. `TorrentSettings` turns the app's settings, the proxy and the
VPN into libtorrent's.

**Disk settings.** One disk thread, files kept open, plain reads and writes, no memory mapping. Android's
shared storage has crashed when many threads opened and mapped files at once.

**Priorities** (`PriorityPlan`). File and piece priorities are worked out from the database row alone.
The task compares them with libtorrent's on every beat and corrects differences: file priorities first,
piece priorities once those have been applied. libtorrent applies file priorities on its disk thread and
resets the pieces when it does, so building on what it reports would bring back old choices.

**Files that are already there.** libtorrent takes any file under a torrent's name for its own and writes
over it. So a new torrent that would meet some gets a folder of its own, unless the user chooses "Use the
existing files"; those stay when the download is cancelled. A magnet link's name is known only once its file
list arrives, so until then it writes nothing, and a small file beside its resume data (`<id>.undecided`)
says that its folder isn't settled, should it be stopped just then. Android leaves other apps' files out of
a folder's list, so the torrent's own paths are asked for one by one; files it may not open aren't offered
for use.

**Web links.** A torrent's files can also come from ordinary web servers. libtorrent stays the only
scheduler: `LocalWebServer` listens on the phone's loopback address and is given to libtorrent as a
standard web seed, and `WebLink` fetches the ranges it asks for.

- The address contains a random token, and nothing is answered while links aren't allowed.
- Before use, one piece is fetched from a link and compared with the torrent's hash, so a wrong file
  fails that link before libtorrent bans the seed.
- Permission is asked before every request, and the ones under way are cancelled when it ends.
- All links share one 12 MiB cache, and only four are checked at once.
- Small requests are answered from shared 256 KiB chunks. Otherwise large pieces would mean thousands of
  tiny requests to the server.
- Handing pieces to libtorrent directly (`add_piece`) was tried and dropped: writing a block that a peer
  was also sending could crash libtorrent.

**Finished torrents.** libtorrent drops its seeds once it has everything it wants. If more files are asked
for later, the task dials the known peers again, and clears and adds them afresh if that doesn't work.

**Peer countries** come from a table in the app, so no address is sent anywhere.

## VPN and proxy

**Only over a VPN.** `AndroidVpnMonitor` follows the app's own default network, so a VPN that leaves the
app out doesn't count. Without a VPN, torrents wait. The session is bound to the VPN's addresses; when
there are none it is sealed to loopback, with DHT, UPnP and local discovery off. Web links are fetched
from the VPN's addresses too, so one opened just as the VPN drops fails instead of going around it.

**Proxy.** HTTP or SOCKS5, for downloads, the Browser and torrents separately.

- Every OkHttp client is set up by `ProxyRouting.route`, the ad blocker's included. When the proxy
  changes, connections that go another way are closed, and a request is refused rather than sent over one.
- "Use proxy for peer connections" is on by default. With it, µTP, port mapping and local discovery are
  off, and DHT works only through SOCKS5. Web links aren't used then, as a proxy can't reach the phone's
  own loopback address.
- At start the setting is announced before anything else runs, and what wants to connect waits until it
  has been read. The engine, the database and the network client are then made off the main thread.
- A WebView can't sign in to every kind of proxy. `BrowserRelay` is a small proxy inside the app that
  does it. It asks for a password made up for each run, since other apps can reach loopback ports too,
  and it never connects directly. Connections that haven't given it are few: the oldest makes way.
- The relay passes requests on with a length or in chunks. After one that isn't a tunnel the connection
  ends, so nothing else a page sends on it can reach the proxy.
- WebRTC can reveal the public address around any proxy, so it is removed from pages, and the frames and
  windows they open, while the Browser uses one.
- If the WebView can't use a proxy, or the saved proxy can't be read, nothing is loaded. OkHttp would
  connect directly to host names `java.net.URI` can't read; names aren't looked up while a proxy is set,
  so those requests fail instead.

## Browser

The Browser uses Android's own WebView, which is updated through the app store independently of
Tailrace.

**Tabs.** Each `BrowserTab` has its own WebView, history and videos. At most four keep a live view;
older ones save their state and are rebuilt when shown. All WebViews share one renderer process, which
can crash or be ended for memory: each tab then drops its view and loads again, rather than taking the
app down with it. A WebView is made with the activity's context, because password managers rely on it.

**The screen.** `BrowserRoute` puts the parts together: `BrowserControls` does what the bar, the menus and
the switcher ask for, `PageState` holds what is shown of a page, `PageLinks` takes the links that are no
page (files, magnet links, other apps), `PageVideoButton` is the round button and `SwitcherState` the tab
switcher. Every WebView's client is a `TabClient`, so a page's requests go through `PageRequests` (proxy, ad
blocker, videos) whether it is on screen, a new window or waiting.

**Questions a page asks.** A wrong certificate and a site's sign-in go through `PagePrompts`: only the tab on
screen may ask, only for the site of its page, and a question goes away with its tab, so it never stands
over another site's page. The address box shows no name or password from an address, and keeps the end of a
long host in view.

**Out of sight.** Pages' timers stop while the Browser isn't on screen, unless a page is handing over a
file. They stop for all WebViews together; Android has no way to stop them for one.

**Private tabs** use a WebView profile of their own. Its cookies and storage are cleared when the last
one closes, and nothing is written to the history. They have colours of their own
(`PrivateTheme`), whatever the app's theme.

**Downloads that need a sign-in.** A download from a page keeps the user agent and the referrer. Cookies
are never stored with it: they are read from the WebView for each request, and only for that host.

**Finding videos.** `VideoDetector` combines a script that looks at the page's players with the requests
the page makes, which also covers players inside frames of other sites. Each address is checked with its
server, away from the screen's thread. A stream is read once (`StreamLoader.look`) and offered as soon as
its best quality is known; the rest follows. Adverts name many addresses, often on slow servers, so one
site gets only a share of the checks, and what an ad server names is never offered. `PageVideos` groups what was
found into videos as the user sees them. The quality the player is on is known from the parts it asks
for, and the height of the picture.

**Files made by a page** (`blob:` links) are handed over by a script in pieces, after asking the user.

**Messages from pages.** The scripts in a page tell the app what they saw through a channel that any frame
can use, an advert's too. So only where a message comes from is believed, as the WebView says it: a frame
can offer files and forms of its own site only, and only the page's own site can ask for a window.

**Suggestions** in the address box come from the phone's bookmarks and history, never from a search
engine.

## Interface

- **Theme.** Material 3 Expressive, with wallpaper colours where Android offers them. Google Sans Flex
  and Roboto Mono are bundled, so they work without Google services. Icons are single vector drawables.
  Colours of the app's own turn a little towards the theme's (`Hct`); `HctTest` compares that with
  Google's Material library, which is only used in tests.
- **Layout.** Phones have a floating navigation bar. From 600 dp there is a navigation rail, and from
  840 dp the list and details are side by side and sheets become dialogs.
- **Large text.** Rows of buttons stack when a label would be cut off (`FittingButtonRow`), and so
  do choices (`ConnectedChoiceGroup`). A line that doesn't fit is said shorter, but read out whole
  (`WholeText`). `RoomForWordsTest` and `ScreensTest` check this.
- **Predictive back.** `BackGestureSurface` draws the gesture between screens as Android's own apps do.
- **Pictures of files.** `SystemThumbnails` makes a small picture of each finished photo and video once.
  `KeptThumbnails` keeps it in the app's cache until its download leaves the list, or its file changes.
  Android has no pictures of videos in a folder picked with the system picker, so the app reads a frame
  of those itself.
- **Fewer redraws.** Lists reuse the same object for a row in which nothing changed (`UnchangedRows`), and
  pages that are out of sight keep what they last showed.

## Languages

English, Spanish, French, German, Brazilian Portuguese and Arabic. The engine has no user-facing text: it
reports reasons, and the screens have the words. Android 13 and later keep the chosen language; before
that `AppLanguage` does. `TranslationsTest` checks that every text, placeholder and plural form is there.

When adding a language, keep `localeFilters` in `app/build.gradle.kts` in step with `AppLanguage.tags`.

## Backups

`BackupManager` writes settings, the list of downloads, bookmarks and site settings as JSON, and an
import adds what is missing. The browser history and the proxy are never included.

- With a password, the file is encrypted with AES-256-GCM, using a key from PBKDF2-HMAC-SHA256 (600,000
  rounds). A lost password can't be recovered.
- Automatic backups keep the newest five, and delete only files they made themselves.
- An import never turns off "Only over a VPN", and a setting an older backup doesn't know keeps its current value.
- A backup may come from anywhere: entries too long for a database row, bookmarks that aren't web pages
  and headers a request can't carry are left out.
- Android's own backup leaves out the database, torrents' data and the proxy. A restored list would point
  at files the new install doesn't own.

## Testing

- **JVM tests** (`app/src/test`) cover the engine against MockWebServer, the parsers, the rules and the
  ViewModels. `ScreensTest` draws the main screens in every language with Robolectric.
- **Device tests** (`app/src/androidTest`) cover migrations, storage, remuxing, the Browser and the main
  flows, with fake repositories where a real one isn't the point.
- **CI** runs the JVM tests and lint, and builds both APKs. Any lint error fails it.
- `DesignCaptureTest` isn't a check: it renders the screens to PNGs when asked. Install both debug APKs
  (`./gradlew :app:installDebug :app:installDebugAndroidTest`), then:

  ```sh
  adb shell am instrument -w -e design true -e theme light \
    -e class com.tailrace.app.ui.DesignCaptureTest \
    com.tailrace.app.debug.test/com.tailrace.app.HiltTestRunner
  adb pull /sdcard/Android/data/com.tailrace.app.debug/files/design/
  ```
