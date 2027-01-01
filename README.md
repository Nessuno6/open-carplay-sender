# Open CarPlay Sender (Beta)

An open-source Android-to-CarPlay sender with a Samsung One UI–styled car launcher, live embedded map home screen, resizable & swappable split screen, full car audio (media, navigation prompts, and Gemini voice assistant with car microphone routing), and in-app beta auto-updates.

> **Status:** Every version is currently flagged as **Beta** (`0.2.0-beta.x`). Tested against wireless CarPlay receivers (including DiPlay on Galaxy Tab S12 Ultra) with BMW/Mini NBT Evo wireless pairing and control-link support.

## Highlights

- **Phone-side encoding & rendering**: All UI rendering, Android `AudioFlinger` mixing/resampling (48 kHz), hardware H.264 video encoding (`KEY_MAX_B_FRAMES=0`, `KEY_LATENCY=1`), and AAC-LC / Opus audio encoding run on the phone so the car head unit only performs lightweight decoding.
- **Live Home screen**: Embeds your preferred live map app (e.g. Google Maps) directly beside the Brief, Home/Work quick-navigation, and Music control cards in non-overlapping freeform windows.
- **Split screen + One UI tap-to-swap handle**: Drag the divider to resize or close a pane, or tap the divider to open a floating swap pill (`⇄`) overlaying both live apps.
- **Full car audio + Gemini**: Routes media (AAC-LC @ 48 kHz), prompts/navigation (Opus @ 48 kHz), and assistant speech + car microphone (Opus @ 48 kHz) over CarPlay audio streams.
- **In-app beta auto-updates**: Checks GitHub Releases (including beta prereleases) automatically every 24 hours via `WorkManager` and on app launch, notifies when a new beta is published, and downloads + installs the APK in-app via `FileProvider`.

## Requirements

- Android 12+ (API 31+)
- [Shizuku](https://shizuku.rikka.app/) running for virtual car display + freeform app windows + audio capture/mic injection (falls back cleanly to the built-in dashboard if Shizuku is unavailable).

## Reporting a problem

In the app, open **Settings → Diagnostics → Report a problem**. It saves a log file to Downloads and opens a GitHub issue with your app and phone details filled in; attach the file there. Without a GitHub account, use **Share logs** instead.

- Shared logs are cleaned first: network, car and device names, hardware addresses and IDs become placeholders such as `<MAC-1>`. Issues are public, so please still look through the file.
- **Save logs** is on by default. Turn it off to keep new session and crash logs from being written to the phone. Logs saved earlier stay until you choose **Clear saved logs**.

## Building

```bash
./gradlew test :app:assembleDebug
```

See [ARCHITECTURE.md](ARCHITECTURE.md) for the module structure and protocol design.
