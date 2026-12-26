# Android skills

These skills are unmodified copies from Google's [android/skills](https://github.com/android/skills),
version 1.0.28, commit `8e780adf75c24cefcd8d0f239c4b9cd0a4227724`. They are licensed under the
Apache License 2.0 (`LICENSE.txt`).

They are copied here because Claude's cloud sessions load skills from `.claude/skills/`, but don't
add plugin marketplaces declared in `.claude/settings.json`. Only the skills that match what
Tailrace uses are included.

| Skill | Folder in android/skills |
| --- | --- |
| adaptive | jetpack-compose/adaptive |
| android-cli | devtools/android-cli |
| android-intent-security | security/android-intent-security |
| android-permissions-security | security/android-permissions-security |
| android-profiler | profilers/android-profiler |
| anr-audit-and-fix | performance/anr-audit-and-fix |
| edge-to-edge | system/edge-to-edge |
| glance-appwidget-updates-and-memory | system/glance-appwidget-updates-and-memory |
| jetpack-compose-performance | jetpack-compose/jetpack-compose-performance |
| navigation-3 | navigation/navigation-3 |
| navigation-event | navigation/navigation-event |
| r8-analyzer | performance/r8-analyzer |
| testing-setup | testing/testing-setup |

To add or update a skill, replace its folder with the one from android/skills and update the version
and commit above.
