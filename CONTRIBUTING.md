# Contributing

Thanks for helping improve SOT Tracker.

## Reporting a bug

Open an [issue](https://github.com/SADR47/sot-tracker/issues/new/choose) and include your phone model,
Android version and app version (shown in Settings). Screenshots help. If you share an exported CSV,
remember it contains your usage history.

## Device reports

Battery and brightness behaviour differs between manufacturers. Reports of how the app behaves on your
phone, especially wrong brightness percentages or gaps in tracking, are very useful.

## Pull requests

1. Fork the repository and create a branch from `main`.
2. Keep changes focused, and add unit tests for analysis logic in `app/src/test`.
3. Run `./gradlew testDebugUnitTest assembleDebug` before opening the pull request.

The app has no third-party dependencies and no internet permission. Changes that add either will not be accepted.

## Code style

Kotlin, standard Android Views built in code, no AndroidX. Follow the existing style and Kotlin conventions.
