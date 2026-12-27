# Work plan: 0.9 to 1.0

What has to happen before 1.0. Tick an item when it is done, and say in the pull request how it was
checked.

## Try on real devices

These can't be checked properly on an emulator. All of them work on a real phone.

- [x] Torrents with a real VPN app: connect and disconnect while they run, with "Only over a VPN" on.
- [x] A torrent written straight to an SD card, with All files access.
- [x] Private tabs on a real site, and saving a file that a web app makes itself.
- [x] Signing in to a site with a password manager, and through a sign-in pop-up.
- [x] Opening and scrolling the app on a slow phone.

## Translations

A native speaker reads the whole app in:

- [ ] Spanish
- [ ] French
- [ ] German
- [ ] Brazilian Portuguese
- [ ] Arabic, including the right-to-left layout

## Known problems

- [ ] An advert whose sound has another sample rate or channel count than the show can sound wrong in the
      combined MP4: the file has room for one description, and the show's is used.
- [ ] Android's share sheet can show a number instead of a file's name. The receiving app gets the right
      name.

Seen only on an emulator, so not in the way of 1.0: the release build has crashed after long, heavy
browsing on an Android 16 emulator. It hasn't happened on a real phone, and the cause isn't known. If the
Browser closes by itself on yours, please report it.

## Release 1.0

- [ ] No known crash or loss of data.
- [ ] JVM tests, device tests and lint pass.
- [ ] README, screenshots and the open-source license list match the app.
