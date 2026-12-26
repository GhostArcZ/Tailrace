# Third-party assets

- `app/src/main/res/font/google_sans_flex.ttf`: Google Sans Flex (variable), SIL Open Font License 1.1, see
  `app/src/main/res/raw/license_ofl_google_sans_flex.txt`. From
  https://github.com/google/fonts/tree/main/ofl/googlesansflex, with only its weight axis kept (3.9 MB to 0.3 MB; the
  app uses no other): `fonttools varLib.instancer GoogleSansFlex.ttf opsz=drop wdth=drop ROND=drop slnt=drop`.
  "Google Sans Flex" is a Google
  trademark: it names the font here and in the licenses screen, never the app.
- `app/src/main/res/font/roboto_mono.ttf`: Roboto Mono (variable), SIL Open Font License 1.1, see `app/src/main/res/raw/license_ofl_roboto_mono.txt`.
- `app/src/main/res/drawable/ic_*.xml` (except `ic_launcher_*`): Material Symbols Rounded, Apache License 2.0,
  from https://github.com/google/material-design-icons.
- `third_party/libtorrent4j/*.jar`: libtorrent4j's native library, built here with a thread-safe OpenSSL. Why and
  how: `third_party/libtorrent4j/README.md`.
- `app/src/main/res/raw/countries.bin`: which country an address is in, made by `third_party/countries/build.py`.
  Source and license: `third_party/countries/README.md`.

The license texts live in `app/src/main/res/raw/` so the app can show them under
Settings → About → Open-source licenses (`ui/settings/About.kt` lists every component that ships).

Development only, not shipped in the app:

- `docs/images/badge-obtainium.png`: Obtainium's badge for the README, GPL-3.0, from
  https://github.com/ImranR98/Obtainium (`assets/graphics/badge_obtainium.png`).
- `.claude/skills/`: skills for Claude from https://github.com/android/skills, Apache License 2.0, see
  `.claude/skills/LICENSE.txt`. Unmodified; the version is in `.claude/skills/README.md`.
