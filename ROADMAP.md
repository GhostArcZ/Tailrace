# Roadmap

Where Tailrace is heading. This is a direction, not a promise, and there are no dates. Ideas and bug
reports are welcome as issues.

## Now: 0.9

The first public version. The planned features are in place and have been tried on a real phone; what
remains before 1.0 is checking the translations and fixing what people report.
[WORKPLAN.md](WORKPLAN.md) has the checklist.

- **Downloads:** several connections, resume, hash verification, changing a link, a queue, speed limits,
  and rules for Wi-Fi, battery and hours.
- **Video:** HLS and DASH with a choice of quality, subtitles, and MP4 or WebM output.
- **Torrents:** magnet links and `.torrent` files, priorities, web links, sharing goals and VPN only.
- **Browser:** tabs, private tabs, bookmarks, ad blocking and finding videos on a page.
- **Privacy:** an HTTP or SOCKS5 proxy, and backups with a password.
- **Six languages,** and layouts for phones, tablets and foldables.

## 1.0

Stability rather than new features:

- Translations read by native speakers.
- Problems reported from 0.9 fixed.

## Later

- **Streams:** reading transport streams and fragmented MP4 inside the app instead of through Android's
  extractor, which runs in another process and is the slowest step of combining a video.
- **More languages,** as people offer to translate and maintain them.

## Not planned

- **Protected (DRM) video.** Tailrace refuses it and won't work around it.
- **Live streams.** They have no end to download to.
- **Accounts, analytics or advertising.**
