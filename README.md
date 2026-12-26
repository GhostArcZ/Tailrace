<p align="center"><img src="docs/images/banner.png" alt="Tailrace: a modern download manager for Android" width="100%"></p>

# Tailrace

A native Android download manager built with Kotlin, Jetpack Compose and Material 3 Expressive.

It splits each download into several connections, resumes after interruptions, checks files against a hash, and can save HLS and DASH video streams as a single MP4 or WebM file. It also has a built-in browser for finding files.

**Android:** 8.0+ (minSdk 26, targetSdk 36). The installed version is shown in Settings → About.

**License:** free and open source under the [GNU GPL v3](LICENSE).

## Download

Signed APKs are attached to each version on the [Releases](../../releases) page. Updates install over the previous version.

<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/GhostArcZ/Tailrace"><img src="docs/images/badge-obtainium.png" alt="Get it on Obtainium" height="80"></a>

To get new versions easily, install [Obtainium](https://github.com/ImranR98/Obtainium), a free app that installs and updates apps straight from their releases. Then tap the badge on your phone: Obtainium opens with Tailrace filled in, and **+** adds it.

## Features

- **Segmented downloads.** Each file is fetched over several connections at once and can resume after a pause, a network loss or an app restart. Servers that allow fewer connections are detected and handled.
- **Reliable in the background.** Uses user-initiated data transfer jobs on Android 14+ and a WorkManager foreground worker on Android 8–13. Notifications offer Pause, Cancel, Retry and Open.
- **Silent retries.** Temporary errors are retried with exponential backoff.
- **Hash verification.** SHA-256, SHA-512, SHA-1, MD5, CRC32 and BLAKE3. The algorithm is picked from the length of the pasted hash. A file that doesn't match is quarantined. You can also compute the hash of any finished file.
- **Change link.** Swap an expired or slow link for a mirror without losing progress. Before resuming, the app checks that the new link has the same size and supports resume.
- **Streaming video.** HLS (`.m3u8`) and DASH downloads with a quality picker (including high frame rates such as 720p60), also for several videos at once. The result is remuxed into one MP4 or WebM file while it downloads.
- **Browser tab.** Built on Android System WebView, with tabs as in Chrome: swipe the address bar sideways to change tab or down to see them all, swipe a tab away to close it, open links in a new tab, and pages that open a new window get their own tab. It detects downloadable files and videos on a page, and the download button follows the quality chosen in the site's player. Private tabs keep no history or cookies, a closed tab can be brought back, bookmarks can go in folders, and files a page makes itself can be saved.
- **Written in place.** Downloads are written straight into their destination as `<name>.part` and renamed when finished. This works for the public Download folder or any folder chosen with the system picker.
- **Organizing.** Search and sort in Downloads and Files, duplicate detection when you add a download, selection of several downloads at once, and a global speed limit, all day or only at certain hours.
- **At certain hours.** Downloads can be kept to a part of the day, such as 1:00 to 6:00: they wait outside it and go on by themselves when it begins.
- **Torrents.** Magnet links and `.torrent` files, also tapped in the Browser or among several links pasted at once: pick the files you want, download in order or first and last pieces first (a video opens sooner), open each file as soon as it is whole, Check files, and keep sharing until a ratio or start sharing a finished torrent again. Details in tabs (Status, Files, Trackers, Peers, Pieces, Info): add, edit and remove trackers, add peers, limits and a sharing goal per torrent, Move to another folder and Save the `.torrent` file. Torrents are written straight into the chosen folder; with Android's optional All files access (Settings → Torrents, for torrents only) that can be any folder on the phone or an SD card. Built on libtorrent.
- **Only over a VPN.** An option to run torrents only while a VPN carries the app's traffic: they wait without one, stop the moment it drops, and are bound to the VPN's own network so nothing slips out another way.
- **Backups.** Settings, the list of downloads and bookmarks in one file, exported when you ask or saved every week to a folder you choose, with a password if you want one.
- **Proxy.** HTTP or SOCKS5, with an optional sign-in, for downloads, the Browser and torrents (each can be left out), with a Test button.
- **Share to download.** Share a link from any app to Tailrace to start a download.
- **About.** Settings shows the app and Android System WebView versions and the open-source licenses, and copies app and device details for a bug report in one tap.
- **Languages.** English, Spanish, French, German, Brazilian Portuguese and Arabic (right to left), following the phone or chosen in Settings.
- **Adaptive layout.** List-detail panes on tablets and foldables. Light and dark themes with dynamic color.

## Screens

Downloads, Browser and Files are the three main tabs, linked by a floating navigation bar. New download, Download details, Change link and Settings open from them.

<table>
  <tr>
    <td width="33%"><img src="docs/images/screenshots/01_downloads.jpg" alt="Downloads list with live speed and progress"></td>
    <td width="33%"><img src="docs/images/screenshots/02_connections.jpg" alt="Download details with eight parallel connections"></td>
    <td width="33%"><img src="docs/images/screenshots/03_verify.jpg" alt="A finished download verified against its SHA-256 hash"></td>
  </tr>
  <tr>
    <td width="33%"><img src="docs/images/screenshots/04_browser.jpg" alt="Browser tab listing the videos found on a page"></td>
    <td width="33%"><img src="docs/images/screenshots/05_stream.jpg" alt="New download sheet with an HLS quality picker"></td>
    <td width="33%"><img src="docs/images/screenshots/06_files.jpg" alt="Files tab with storage use and categories"></td>
  </tr>
</table>

## Building

Requirements:

- JDK 17 or newer
- Android SDK with platform **37.1** installed (needed at compile time by Compose 1.13 and Material 3 1.5; runtime behavior follows targetSdk 36)

```sh
./gradlew assembleDebug        # debug APK, app id com.tailrace.app.debug
./gradlew assembleRelease      # minified release APK, app id com.tailrace.app
./gradlew assembleRelease -PperPhoneType   # the same as two smaller APKs, for 64-bit and 32-bit phones
```

The debug build includes the `x86_64` libtorrent library for emulators; the release build ships only the ARM ones (`arm64-v8a`, `armeabi-v7a`).

The release build has no signing config in the repo, so sign it with your own key (for example with `apksigner`). Keystores and password files are ignored by git.

The debug build has its own app id, so it can be installed next to a release build.

## Testing

```sh
./gradlew testDebugUnitTest              # JVM unit tests, plus MockWebServer engine tests
./gradlew connectedDebugAndroidTest      # instrumented tests (Room, migrations, Compose UI)
```

The unit tests cover segment math, resume rules, hash vectors for all six algorithms, change-link rules, HLS/DASH parsing and remuxing, and the download engine against a mock HTTP server. They also draw the main screens in every language, without a phone, and fail when a button's text is cut off (set `TAILRACE_SCREENS` to a folder to get the pictures). The device tests cover the database and its migrations, plus the main screens with fake data.

## Tech stack

Kotlin 2.4 · Jetpack Compose (BOM 2026.11) · Material 3 1.5 (Expressive APIs) · Material 3 Adaptive · Navigation Compose · Hilt · Room · DataStore · WorkManager · OkHttp · libtorrent4j (libtorrent 2) · kotlinx.coroutines · Bouncy Castle (BLAKE3)

## Project layout

A single `:app` module with strict package boundaries:

```
com.tailrace.app
├── domain/      models (Download, Segment, statuses, hash algorithms)
├── data/        Room database, DataStore settings, repositories, file storage
├── engine/      HTTP probing, segment planning and writing, retries, hashing,
│                change link, HLS/DASH streams and remuxing
├── background/  transfer jobs/workers, scheduled starts, notifications
└── ui/          Compose screens, theme and shared components
```

## Documentation

- [ARCHITECTURE.md](ARCHITECTURE.md): how the app is built, and why
- [ROADMAP.md](ROADMAP.md): where the project is heading
- [WORKPLAN.md](WORKPLAN.md): what is left before 1.0

## Contributing

Bug reports and pull requests are welcome. For a bug, Settings → About → Copy app and device details gives the app, Android and WebView versions in one tap. Before a pull request, run `./gradlew testDebugUnitTest lintDebug`. Contributions are accepted under the GPL v3.

## Third-party assets

Google Sans Flex and Roboto Mono fonts (SIL Open Font License 1.1) and Material Symbols icons (Apache License 2.0). See [third_party/README.md](third_party/README.md). Every open-source component in the app, with its license text, is listed in the app under Settings → About → Open-source licenses.

## License

Tailrace is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version. It is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See [LICENSE](LICENSE) for the full text.

The third-party fonts, icons and libraries listed above keep their own licenses.
