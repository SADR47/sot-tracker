<div align="center">

<img src="docs/icon.svg" width="96" alt="">

# SOT Tracker

**Know your real screen-on time, and what's draining your battery.**

[![Release](https://img.shields.io/github/v/release/SADR47/sot-tracker)](https://github.com/SADR47/sot-tracker/releases/latest)
[![CI](https://github.com/SADR47/sot-tracker/actions/workflows/ci.yml/badge.svg)](https://github.com/SADR47/sot-tracker/actions/workflows/ci.yml)
![Android 12+](https://img.shields.io/badge/Android-12%2B-3DDC84)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

<img src="docs/screenshots/now.png" width="23%" alt="Screen-on time for the current charge">
<img src="docs/screenshots/insights.png" width="23%" alt="Insights">
<img src="docs/screenshots/drain.png" width="23%" alt="What affects your drain">
<img src="docs/screenshots/history.png" width="23%" alt="Charge history">

</div>

SOT Tracker measures screen-on time (SOT) for every charge, projects what a full charge would give you,
and shows what is using your battery. It runs entirely on your phone: no root, no PC, no internet permission.

## Features

- **Screen-on time per charge**, split into screen-on and screen-off drain
- **Projected SOT** for a full 100% → 0% charge, compared with your average
- **Battery curve** for each charge with screen-on periods marked; touch it to inspect any moment
- **Insights** in plain language: idle drain, overnight drain, the biggest-draining app, weak signal, brightness
- **Battery use by app**, estimated on screen and in the background
- **What affects your drain**: drain rates by Wi-Fi / 4G / 5G, signal strength and brightness
- **History** with average and best projected SOT per charge
- **Charge alert** at 80, 85, 90 or 100%
- **CSV export and import**, adjustable history length, light and dark theme

## Install

1. Download the latest `SotTracker-vX.Y.Z.apk` from [Releases](https://github.com/SADR47/sot-tracker/releases/latest).
2. Open it on your phone and allow installs from that source when asked.
3. Follow the short setup, which explains each permission before asking for it.

Requires Android 12 or newer. Each release includes a SHA-256 checksum.

## Privacy

SOT Tracker has **no internet permission**, so it cannot send data anywhere. There are no ads, analytics or accounts.
Everything it records stays in the app's private storage until you export or delete it.

| Permission | Used for |
|---|---|
| Usage access | Which apps were on screen or running in the background. Optional; only the per-app breakdown needs it. |
| Unrestricted battery | Keeps tracking reliable on phones that stop background apps. |
| Notifications | The status notification Android requires for background tracking, and charge alerts. |
| Network state | Whether you are on Wi-Fi or mobile data. |
| Run at startup | Resumes tracking after a restart. |

## FAQ

**Can this app recalibrate my battery for more SOT?**
No app can. The battery's fuel gauge calibrates itself, and deliberate 0–100% cycles only add wear.
More SOT comes from finding and reducing drain, which is what this app shows you.

**How accurate are the per-app numbers?**
They are estimates. Screen-on drain is split by how long each app was in front; background drain above a normal
standby baseline is split between apps that were running in the background at the time.

**Tracking has gaps on my phone.**
Some manufacturers stop background apps aggressively. Set SOT Tracker's battery usage to *Unrestricted*
in your phone's app settings. Settings → Tracking in the app shows what is missing.

## Building from source

Requires JDK 17 and the Android SDK (API 35).

```sh
./gradlew testDebugUnitTest assembleDebug
```

## Contributing

Bug reports, device reports and pull requests are welcome. See [CONTRIBUTING.md](CONTRIBUTING.md).

## License

[MIT](LICENSE)
