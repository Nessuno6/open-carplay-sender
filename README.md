# DriveBeam (Beta)

**Connects Android phones to wireless CarPlay screens, no iPhone needed.** DriveBeam connects a Samsung Galaxy or other Android phone to a car screen or receiver that supports wireless CarPlay, and shows your Android apps on it.

It was called Open CarPlay Sender until `0.3.0-beta.13`. It is an open-source app with a car launcher in Samsung One UI or Material 3 Expressive style, live embedded map home screen, resizable & swappable split screen, full car audio (media, navigation prompts, and the Gemini or Bixby voice assistant with car microphone routing), and in-app beta auto-updates.

> **Status:** this is a **public preview**: `0.3.0-beta.1` was the first version meant for others to try, and everything before it an early test build. It is still a **beta**, so expect rough edges. Tested against wireless CarPlay receivers (including DiPlay on Galaxy Tab S12 Ultra) with BMW/Mini NBT Evo wireless pairing and control-link support.

## Screenshots

| | One UI | M3 Expressive |
|---|---|---|
| Dark | ![Home page in One UI style, dark](docs/screenshots/oneui-dark-home.jpg) | ![Home page in M3 Expressive style, dark](docs/screenshots/m3e-dark-home.jpg) |
| Light | ![Three apps in One UI style, light](docs/screenshots/oneui-light-three-apps.jpg) | ![Three apps in M3 Expressive style, light](docs/screenshots/m3e-light-three-apps.jpg) |
| Assistant | ![Gemini listening over the home page](docs/screenshots/m3e-dark-gemini.jpg) | ![Bixby's light while it listens](docs/screenshots/m3e-dark-bixby.jpg) |

Taken on a tablet with a CarPlay receiver app. The contacts are made up.

## Highlights

- **Phone-side encoding & rendering**: All UI rendering, Android `AudioFlinger` mixing/resampling (48 kHz), hardware H.264 video encoding (`KEY_MAX_B_FRAMES=0`, `KEY_LATENCY=1`), and AAC-LC / Opus audio encoding run on the phone so the car head unit only performs lightweight decoding.
- **Samsung Auto-style Home screen**: A floating sidebar, your live map app (e.g. Google Maps), a greeting or next calendar event, music controls, and a DeX-style taskbar you can turn off.
- **Weather**: If you want, the greeting shows the sky and temperature outside, from [Open-Meteo](https://open-meteo.com/) (CC BY 4.0).
- **Typing**: Your normal keyboard, letters in a circle for the car's knob like in a BMW or Mini, or the keyboard on the phone for your passenger.
- **Back to your car**: A button with your car's own logo leaves CarPlay for the car's screen.
- **Split screen + One UI tap-to-swap handle**: Drag the divider to resize or close a pane, or tap the divider to open a floating swap pill (`⇄`) overlaying both live apps.
- **Two styles**: One UI or Material 3 Expressive, for the phone app and the car screen alike, each with its own icons, shapes and motion. Switch any time in the settings.
- **Four app icons**: One UI or Material, light or dark. Choose one under **Settings → Appearance**.
- **Gemini or Bixby**: Pick who answers on the car screen and to the car's voice button. Each shows its own light while it listens; Bixby's answers are spoken in the car and written on the phone.
- **Full car audio**: Routes media (AAC-LC @ 48 kHz), prompts/navigation (Opus @ 48 kHz), and assistant speech + car microphone (Opus @ 48 kHz) over CarPlay audio streams.
- **Phone calls** (off by default): Normal calls through the car's speakers and microphone, with a card on the car screen that says who calls, and Answer, Decline, Mute and Hang up. Turn it on under **Settings → Phone calls over CarPlay**. The app may then see, answer and end your calls; names and numbers are not saved or logged, and nothing is recorded. Emergency calls stay on the phone. Not every phone allows this, so there is a test.
- **Connects by itself**: Starts CarPlay when a car you have used before connects over Bluetooth, without opening the app.
- **Light and dark look**: Follows the car's day and night mode, or choose one in the car settings.
- **App combinations**: Opens two or three apps together from the bar at the bottom, such as Maps 70%, Spotify 15% and favourite contacts 15%. Set them up in the phone app.
- **Messages** (off by default): Shows new messages on the car screen, reads them aloud in their own language and sends your quick replies. Messages are not stored.
- **In-app beta auto-updates**: Checks GitHub Releases (including beta prereleases) every time you open the app and every 24 hours via `WorkManager`, notifies when a new beta is published, and downloads + installs the APK in-app via `FileProvider`.

## Download

Get the latest APK from [Releases](https://github.com/Nessuno6/drivebeam/releases). After that, the app updates itself.

The first time, the app shows how to set it up. The most important step: **pair and connect the phone and the car over normal Bluetooth first**, as for calls and music, then tap the car's name under **Cars**. You can read it again under **Settings → How to use**.

## Requirements

- Android 12+ (API 31+)
- [Shizuku](https://shizuku.rikka.app/) running for virtual car display + freeform app windows + audio capture/mic injection (falls back cleanly to the built-in dashboard if Shizuku is unavailable).

## FAQ

### Can I use CarPlay with an Android phone?

Not with Android alone: CarPlay is made for the iPhone. This app makes the phone act as the sending side of wireless CarPlay, so a CarPlay screen can show Android apps such as Google Maps and your music player.

### Does it need root?

No. It uses [Shizuku](https://shizuku.rikka.app/), which works without root. Without Shizuku you get a simpler built-in dashboard instead of your real apps.

### Why does it need Shizuku, and does it keep working away from Wi-Fi?

DriveBeam needs Shizuku to create the virtual display where your regular Android apps run, and to route car audio and microphone input. Without Shizuku it falls back to a basic built-in dashboard without your apps. It works on Samsung phones as well (development runs on a Galaxy S25 Ultra). If standard Shizuku stops when you leave Wi-Fi or will not start, try [Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next): start it once at home and it keeps running after you leave Wi-Fi, until the phone restarts.

### Does it work with my car?

It is a beta, so please try it and report back. It has been tested against the DiPlay receiver on a tablet. It also connects to a Mini F60 (EntryEVO) and shows its picture there; other BMW and Mini head units (NBT Evo, EntryNav2) are supported but untested. Your car or adapter needs **wireless** CarPlay; a USB-only CarPlay connection is not supported.

### My car only has wired CarPlay. Will it work, or can I use a wireless CarPlay adapter?

Wired CarPlay over USB is not supported, because Android cannot act as a USB CarPlay sender without root. A USB adapter that converts wired CarPlay into **wireless** CarPlay should work in theory, since DriveBeam speaks wireless CarPlay, though no specific adapter is confirmed yet. If you try one and it does not connect, please send a log under **Settings → Diagnostics → Report a problem** (see [Reporting a problem](#reporting-a-problem)).

### My screen is not a touchscreen. Can I use the car's controller, such as BMW's iDrive?

Yes. The car's knob moves through the interface, and it types with letters in a circle. Both worked when tested, but not yet on a BMW NBT Evo. Some things are still awkward without touch, and making that easier is on the [to-do list](#known-problems-and-to-do). If something is hard to reach, please [tell us](https://github.com/Nessuno6/drivebeam/issues).

### Is it the same as Android Auto?

No. Android Auto needs a car that supports it and only shows apps made for it. This app connects over wireless CarPlay instead, and shows regular Android apps.

### My car already has Android Auto. Can I still use DriveBeam?

Yes, as long as your car (or an adapter) supports **wireless CarPlay**. DriveBeam connects over CarPlay rather than Android Auto, so you can use it to run regular Android apps on the car screen, or to use the full display on cars where Android Auto only fills part of the screen (such as some Ram and Stellantis trucks). It cannot add wireless Android Auto to a car that only has wired Android Auto.

### Can it work the other way around (iPhone on Android Auto, or wired Android Auto to CarPlay)?

No. DriveBeam only lets an Android phone connect to a wireless CarPlay screen.

### Which phones does it work on?

Android 12 or newer. Any Android device with Bluetooth, Wi-Fi and Shizuku should work, including Android tablets or Android head units connecting to a wireless CarPlay screen or HUD. The interface comes in Samsung One UI and Material 3 Expressive style. Development happens on Samsung Galaxy phones; other devices may behave differently.

### Does sound and the microphone work?

Music does, with Shizuku running. Navigation does with the DiPlay receiver on a tablet; a Mini played music but no navigation, so beta.15 sends navigation along with the music in such cars, which nobody has confirmed yet. Notifications are silent while the car is connected, unless you turn on **Settings → Notification sounds**. Gemini with the car's microphone is confirmed only with the DiPlay receiver on a tablet, and it often answers only in writing there. In a Mini, Gemini and Bixby do not work properly yet; see [Known problems and to-do](#known-problems-and-to-do). If the assistant does not hear you in your car, try the phone's microphone under **Settings → Assistant's microphone**.

### Which voice assistants are supported?

Gemini and Bixby for now. Only assistants that start listening right away without taking over the whole screen are offered; other assistants are being looked at, though it is not yet certain whether they meet those requirements.

### My car shows up (or pairs over Bluetooth), but it will not connect. What should I do?

Pair and connect the phone to the car over normal Bluetooth first (as for calls and music), turn Wi-Fi on and make sure Shizuku is running, then tap the car under **Cars** (or **Pair a new car** if it is not listed). If it keeps connecting without getting anywhere, pair again from the start. This fixed it in a Geely Cityray:

1. Remove the car from the phone's Bluetooth settings, and remove the phone from the car.
2. In the app's settings, turn on **Wait for car to connect**.
3. Under **Cars**, tap **Pair a new car**.
4. In the car, add a new phone from the CarPlay or phone connection menu, and choose CarPlay if it asks.
5. Wait about two minutes.

If it still fails or asks to restart, open **Settings → Diagnostics → Report a problem** to share a cleaned log on GitHub; see [Reporting a problem](#reporting-a-problem).

## Known problems and to-do

**Known problems**

- Gemini often answers only in writing when you open it with the app's button. It does the same when you hold the phone's home or side button: it speaks when you call it with "Hey Google".
- Gemini and Bixby do not work properly in a Mini (EntryEVO) yet.
- Small drawing errors can show at the corners of the normal keyboard on the car screen.

**Not confirmed yet**

- Normal phone calls through CarPlay on other phones than a Galaxy S25 Ultra, and in other cars than a Mini F60
- Assistants while the phone is locked
- Other BMW and Mini units (NBT Evo, EntryNav2)

**To do**

- Make Gemini speak its answers when it is opened from the car screen.
- Draw the sidebar, the taskbar and the other parts of the car screen together (beta.17). Each is a window of its own now, which costs graphics power and fills the phone's list of recent apps.
- Make the car screen easier to use without touch, with only a knob such as BMW's iDrive controller.
- Support older units that need Apple's older pairing method (MFi-SAP), if any turn up.

**Maybe later**

- Normal phone calls through CarPlay on more phones. A Galaxy S25 Ultra allows it; each phone is different, so the settings have a test.

**Not planned**

- CarPlay over USB
- CarPlay Ultra. It needs a car made for it, and hardly any exist yet.

## What this project will not do

These are limits we chose, not missing features. Please do not ask for them or send changes that add them.

- **No Apple code or secrets**: no keys, certificates, firmware or other files of Apple's, and nothing from documents that Apple shares only with members of its accessory program (MFi). What the app knows about the protocol comes from open-source projects, published descriptions and how receivers behave.
- **No way around copy protection**: some apps, such as video services, block their picture from being shown on other screens (`FLAG_SECURE`, DRM). The app respects that, and those apps stay black or refuse to play.
- **No claim to be official**: the project is not made, approved or certified by Apple, Samsung, Google or a car maker, and will not tell its users that it is.

## Reporting a problem

In the app, open **Settings → Diagnostics → Report a problem**. It saves a log file to Downloads and opens a GitHub issue with your app and phone details filled in; attach the file there. Without a GitHub account, use **Share logs** instead.

- Shared logs are cleaned first: network, car and device names, hardware addresses, IDs and the apps you used become placeholders such as `<MAC-1>`. Issues are public, so please still look through the file.
- **Save logs** is on by default. Turn it off to keep new session and crash logs from being written to the phone. Logs saved earlier stay until you choose **Clear saved logs**.

## Building

```bash
./gradlew test :app:assembleDebug
```

Needs JDK 17 or newer and the Android SDK platform 37.1; Gradle fetches the rest.

For screenshots without real contacts, `adb shell settings put global carplaysender_demo_contacts 1` shows made-up ones; `0` ends that.

See [ARCHITECTURE.md](ARCHITECTURE.md) for how the app is built, and [docs/PROTOCOL.md](docs/PROTOCOL.md) for how wireless CarPlay works, step by step.

## License

[MIT](LICENSE). Some icons come from [oneui-icons](https://github.com/thatjoshguy67/oneui-icons), also MIT, and some from [Material Symbols](https://github.com/google/material-design-icons), Apache 2.0. The key sounds in `app/src/main/res/raw` are those of the [Android Open Source Project](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/data/sounds/effects/ogg/), Apache 2.0. [Third-party notices](licenses/THIRD_PARTY_NOTICES.md) lists everything, with the full licence texts.

This project is not affiliated with or endorsed by Apple, Samsung, Google or BMW. CarPlay and iPhone are trademarks of Apple Inc.
