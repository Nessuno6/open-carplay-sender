# Architecture and phase plan

An Android phone acts as the *phone side* of wireless CarPlay and shows a car head unit whatever a `DisplaySource` draws.

This file covers how the app is built. What it says to the car, message by message, is in [docs/PROTOCOL.md](docs/PROTOCOL.md).

## Modules

```
open-carplay-sender/
├── core-protocol/       Pure JVM. Wire formats, crypto, pairing, iAP2, RTSP session, video stream, HID
├── android-transport/   Bluetooth RFCOMM, Wi-Fi Direct / access point, discovery, H.264 and audio codecs, key storage
├── display-common/      Head-unit HID input -> Android MotionEvent / KeyEvent, shared by all display sources
├── shizuku-display/     Virtual display for real apps, audio capture and mic injection, through Shizuku
├── ui-dashboard/        Fallback DisplaySource: our own Compose dashboard, needs no privileges
├── ui-car-launcher/     Samsung Auto-style sidebar, home, all apps and settings, shown on the Shizuku display
└── app/                 Phone UI, foreground service, the car screen's host (AppsCarScreen), on-phone preview
```

```
app              -> android-transport, shizuku-display, ui-dashboard, ui-car-launcher, core-protocol
shizuku-display  -> display-common, core-protocol
ui-car-launcher  -> ui-dashboard (styles and components only)
ui-dashboard     -> display-common, core-protocol
display-common   -> core-protocol
android-transport-> core-protocol
```

`display-common` exists so the privileged source and the fallback translate car input identically without depending on each other.

## Display sources

Everything above the encoder is a `DisplaySource`; the CarPlay session does not know which one is active.

| | `AppsCarScreen` on a `ShizukuDisplaySource` | `DashboardDisplay` (fallback) |
|---|---|---|
| Shows | The launcher and any installed app | Our Compose dashboard |
| Needs | Shizuku running and allowed | Nothing |
| Display | Trusted, own display group, always unlocked | Private to this app |
| Input | Injected system-wide to that display | Dispatched to our own window |

Selection: `SenderController.Screen` follows `ShizukuAccess` for the whole session. Shizuku ready means the launcher, anything else means the dashboard, and it switches in both directions on the same encoder surface without interrupting the video. While Shizuku is still connecting it waits 3 seconds before showing the dashboard. Shizuku does not report a service that dies before connecting, so `ShizukuAccess` tries again after 5 seconds, then at growing intervals.

### How `shizuku-display` works

`CarDisplayService` (AIDL `ICarDisplayService`) is started by Shizuku in its own process as uid 2000. It creates one `VirtualDisplay`, starts apps on it, and injects input into it; it accepts no other display id, and calls from a caller whose display was replaced are rejected. It is not a daemon, so it and its display end with the app.

Its log lines go to logcat and, through `ICarLogSink`, to the app's own log, so problem reports include them. Increase the `version` in `ShizukuAccess` whenever the AIDL changes, or Shizuku may keep running the old service.

Findings from the proof of concept on a Galaxy S25 Ultra (Android 17, One UI 9):

- A display whose surface is `null` is turned **off** and its apps pause. The encoder surface must stay attached for the whole session.
- The keyboard opens on the phone unless the display's IME policy is set to *local*. With it, the keyboard follows whichever display was touched last.
- Apps keep running on the car display while the phone is on another app, locked, or asleep. Car touches do not wake the phone.
- An app can be given exact window bounds (freeform), including beside a sidebar, without a title bar.
- That holds for Samsung only. Android's own window manager draws a title bar on every freeform window if the phone has no desktop mode (`CaptionWindowDecorViewModel`, such as on a Pixel 7a), and after `resizeTask` or a relaunch at new bounds it leaves the window's picture where it was. So on other phones `CarDisplayService` uses multi-window mode, the one of split screen, and moves windows with a transition.
- Turning the knob moves focus inside apps that support keyboard focus (checked in Spotify).
- Density has to scale with resolution. 160 to 240 dpi suits a 720-pixel-tall screen; `ShizukuDisplaySource.densityFor` scales that up for sharper ones.
- Apps that mark their windows secure (banking, DRM video) show black. This is enforced by Android and is not worked around.

Learned while building the launcher:

- Android widens freeform windows to 220dp unless the activity declares a smaller `minWidth`.
- A new window is shifted by 30dp when it would start in the corner of another one, so bounds are set again after every launch.
- `getTasks` lists windows topmost first, and the first one has focus. Windows hidden behind others still count as visible.
- A process started by the shell has to set up the media service manager itself before it can read media sessions.

The service uses platform methods that are not public API (display constructor, `startActivityAsUser`, `injectInputEvent`, `setDisplayImePolicy`, `getTasks`, `resizeTask`, `setFocusedTask`, `setMediaServiceManager`). A platform update can break them; the dashboard is the safety net.

## Car launcher (`ui-car-launcher`)

Modelled on Samsung Auto as it looks in DeX. The sidebar, the content and the taskbar are activities in windows that never overlap; apps open in windows with the content's bounds. The launcher only draws and asks: `AppsCarScreen` in `app` implements `CarLauncherHost` and does the work through the Shizuku service. The activities are exported, because the shell starts them, but guarded by a permission that only the system and the shell hold.

In split screen a third window of ours fills the gap between the apps: the handle. While the handle is dragged, `CarOverlay` in the service shows cards at the new sizes; the apps are resized in one step on release. The same overlay paints round corners over the apps, which Android only rounds on the phone's own screen; it draws on bare surfaces (`SurfaceControl`), which only the shell may put on a display and which never take touches. The overlay also draws the assistant's light: around the display for Gemini (`GlowPainter`), from the lower edge for Bixby (`RisingLightPainter`). It snaps to the middle, keeps each app at 25% or more, and closes an app when dragged to its edge. Tall screens stack the apps.

The assistant button and the car's voice button start the assistant picked in the settings (`Assistants`), by default the phone's own. That one starts listening via `SearchManager.launchAssist(invocation_type = 6)` (with `ACTION_VOICE_COMMAND` as fallback, and `VOICE_ASSIST` if it neither opens a window nor listens within three seconds), because Google's `HandsFreeActivity` refuses `ACTION_VOICE_COMMAND` when no Bluetooth HFP headset is connected. When the assistant opens an Activity window (such as Gemini's `FloatyActivity`) on the phone, it is moved to the car display and floats over the apps there. Assistants paint a screenshot of the phone behind themselves, so `AssistScreenshot` turns Android's setting for it off for that moment and restores it, after a crash at the next start. With that turned off in the car settings it gets a card at the bottom right (`CarLayout.assistant`) instead. Either way it is in a freeform window so Android keeps it above full-screen ones; if it handles the turn inside its `VoiceInteractionSession`, audio and microphone still route over CarPlay. Not tested yet with the phone locked.

An assistant that is not the phone's own is started through its own activity: `ACTION_VOICE_ASSIST` for Google, `ACTION_VOICE_COMMAND` for Bixby. Only assistants that listen at once and leave the apps in view are offered; Claude opened its whole app and Alexa a page of its own, both without microphone permission. Bixby draws its bar on the phone whatever display it is given, and a separate package records for it (`com.samsung.android.bixby.wakeup`, system uid). So the light follows that package's use of the microphone (`isListening`, through `AppOpsManager`), and the car's microphone is injected for its uid.

The knob turns within a window; nudging it left or right moves between the sidebar and the apps. The car's Home button shows the home page, and pressing Home again while already on the home page toggles focus between the sidebar and the home cards so rotary-only controllers without sideways nudge can reach the sidebar.

The brief card shows the date, or the next calendar event if the user allows it.

Measured from screenshots; use fractions, because car screens vary.

| Part | Samsung Auto | How we build it |
|---|---|---|
| Sidebar | 13% wide, full height: clock, battery and signal, assistant, map, music, settings, home / all-apps toggle. The active app's icon is larger | Our own window at the display's left edge, drawn as a floating panel. Assistant, map, music and phone, then split screen and all apps / home |
| Open app | Fills the rest of the screen beside the sidebar | Freeform window at those bounds. Proven with Google Maps: exact fit, no title bar |
| Home | Map card (about 57% of the content width), brief card and music card stacked beside it, large rounded corners, dark blue gradient | Compose. Music card from the active media session |
| Map card | Live map with Home / Office shortcuts | On landscape screens the map app itself, without shortcuts, which crowded the card. Another app's window cannot be drawn on, and a window over it would end up behind it at the first touch, so two narrow windows cover the margins above and below (`MapTopActivity`, `MapBarActivity`). They close themselves with the live map |
| All apps | Five large icons per row, labels below, user-managed list | Compose grid of the user's chosen apps, with as many columns as fit |
| Settings | Rounded cards, 48dp+ rows, blue switches and sliders | Compose, in the chosen style |

The bottom bar is DeX's taskbar around Samsung Auto. `TaskbarActivity` recreates it: all apps, then phone, messages and browser (Samsung's if installed, else Google's, else the phone's default), then last app, home and back. It takes no keys, so the knob skips it, and it can be turned off in the car settings for more room.

Not reproducible: Samsung's brief ("Now Brief") and other private services have no public interface; that card shows weather or calendar instead. Samsung's wallpaper and artwork are not copied. App icons come from the installed apps, so on a Galaxy phone they look the same.

## Phases

| Phase | Content | State |
|---|---|---|
| 1 | Protocol core and tests | Done |
| 2 | Session client, video, touch, dashboard, Bluetooth bootstrap | Done, tested against DiPlay on a tablet |
| 3 | Shizuku virtual display proof of concept, previewed on the phone | Done |
| 4 | Feed the Shizuku display into the CarPlay encoder; `ui-car-launcher` with dock, switcher, split screen and knob focus; automatic fallback | Done, tested against DiPlay on a tablet |
| 5 | Audio: media, navigation prompts, microphone/assistant, VoIP readiness | Done, tested against DiPlay on a tablet (media AAC-LC, Maps prompts Opus, Gemini mic via `r_submix`) |
| 6 | Real head units: Mini/BMW NBT Evo & EntryNav2 protocol gaps, pairing mode, iAP2 over Wi-Fi | Implemented and unit-tested, and adjusted to EntryEVO behaviour in beta.15 to beta.18. Picture and music stream confirmed in a Mini F60 (EntryEVO) with beta.20. Legacy MFi-SAP is still unbuilt, if older units need it |

## Car audio (`CarAudioController` & `CarAudioBridge`)

Audio uses AirPlay RTP/ChaCha20-Poly1305 encrypted streams negotiated per channel (`SETUP` / per-stream `TEARDOWN`) alongside `AudioPolicy` dynamic mixes registered inside the Shizuku shell process (`CarAudioBridge`):

- **Media (type 102, AAC-LC 48 kHz stereo)**: `ROUTE_FLAG_LOOP_BACK` mix capturing media/game/unknown usages, opened when something audible plays and closed after 2.5 s of silence, or while the car owns the sound. The app does not duck music under prompts itself: `duckAudio` / `unduckAudio` are implemented in `CarPlaySession`, but nothing calls them yet.
- **Navigation prompts (type 101, Opus 48 kHz mono)**: `ROUTE_FLAG_LOOP_BACK` mix capturing navigation, assistant, accessibility, notification and alarm usages, with clean per-stream `TEARDOWN` between prompts while video stays alive.
- **Assistant & car microphone (type 100, `speechRecognition` Opus 24 kHz mono)**: bidirectional stream with `MIX_ROLE_INJECTOR` (`r_submix`) routing the car's microphone directly into the assistant's `AUDIO_SOURCE_VOICE_RECOGNITION`. Requires `Binder.clearCallingIdentity()`, a shell-identity `Context`, Android 17 `setPersistent(true)` on the `AudioMix`, and a 100 ms silence keep-alive while idle. Music shares the car's main channel, so `MainAudioChannel` closes it first; `VoiceLink` then asks for one listed format after the other. A fourth capture takes what the assistant apps play under usages the others do not match, and the phone's own microphone is used if the car sends none within a second. `AssistantTurn` keeps the stream open while the assistant listens. `PlayerWatch` logs for 30 seconds which app plays and records what on which device, and `SoundLevel` how loud the car's microphone was. In the settings the user can leave assistants the phone's microphone; the car's stays open, so the car behaves the same.
- **Internet calls (type 100, `telephony`)**: once the phone has been in `MODE_IN_COMMUNICATION` for 700 ms, call audio and the car's microphone are routed over CarPlay. Not recorded as tested.
- **Cellular calls**: intentionally left on the car's Bluetooth HFP / phone; only `MODE_IN_COMMUNICATION` starts a CarPlay call stream.

## Mini Countryman (F60) and related BMW head units

Implemented from research and adjusted to how an EntryEVO unit behaves. A Mini F60 with EntryEVO connects, shows the launcher and accepts the music stream (beta.20); the details are in the protocol document. The phone needs no Apple certificate; the car proves itself.

The differences in the protocol are listed in [docs/PROTOCOL.md](docs/PROTOCOL.md#15-bmw-and-mini-differences). How the app handles them:

1. **No `0x4301`**: `Iap2Bootstrap.negotiateWifi` returns once the Wi-Fi details arrive, and `keepAlive` keeps the Bluetooth link open and still accepts a late `0x4301`. `SenderController` waits 1.5 s for it, then joins the Wi-Fi and looks for the service through mDNS, the car's invitation, a port scan and the gateway's usual ports.
2. **Pair a new car**: `BluetoothServiceHost` keeps the Wireless iAP, CarPlay and Wireless iAP v2 service records published while the phone is discoverable for 300 s, and accepts any car that connects.
3. **iAP2 over Wi-Fi**: `Iap2Tunnel` runs over stream type 130, or over `iAPSendMessage` commands for older units. Receivers that want neither, such as DiPlay, are unaffected.
4. **Who connects first**: a *Wait for car to connect* switch, and a 2.5 s head start for the car when it is off.
5. **Screen and sound ownership**: an initial `modesChanged` claims the screen, and `changeModes` from the car is followed for both.
6. **`_carplay-ctrl._tcp`**: `CarPlayCtrlAdvertiser` advertises it with the phone's real Bluetooth address, read through Shizuku, and waits for the car's invitation.
7. **Keep-alive**: `/feedback` and a video keep-alive packet every second, plus UDP packets if the car names a `keepAlivePort`.
8. **Pairing headers**: several `X-Apple-HKP` values are tried until the car accepts one.
9. **Missing display details**: `/info` is asked for again in other ways, and 800x480 is assumed if the car never answers.
10. **Repeated `SYN`**: `Iap2DeviceLink` negotiates again and answers with `SYN+ACK` (EntryNav2).
11. **1280x480 screens**: the layout fits (166 px sidebar, 50.4 dp icons), and pressing `HOME` on the home page moves the focus between the sidebar and the cards, for knobs without a sideways nudge.

## Added during the beta

- **Live embedded Home map**: `AppsCarScreen` places the map app, the edges of its card and the home widgets (brief and music) in windows that do not overlap, so touching a widget never covers the map.
- **Tap-to-swap split handle**: Tapping `SplitHandleActivity` raises it above both live split apps (`setFocusedTask` + `resizeTask`) and displays a centered One UI swap pill (`⇄`) overlaying both panes; tapping outside dismisses cleanly and dragging continues to resize/close panes.
- **Voice/Gemini audio smoothness**: Cached UDP `InetAddress` resolution, phase-continuous inaudible keep-alive, hardware-clock-paced forwarding from `runPromptLoop`, non-blocking `SPEECH_SPEAKING` mode transitions, start-chime filtering, and `VOICE_LATENCY_MS = 240` for Wi-Fi Direct jitter resilience.
- **In-app beta auto-updater**: `AppUpdater` + `UpdateCheckWorker` check GitHub Releases (`/releases?per_page=10`, supporting beta prerelease tags) each time the app is opened, every 24 hours and on demand, post background notifications, and download + launch the APK installer via `FileProvider`.
- **Automatic start**: `AutoConnectReceiver` reacts to a known car's Bluetooth connection and starts `SenderService`, which publishes the CarPlay services. Cars close Bluetooth once CarPlay runs, so that is not taken as the car leaving; an automatic session ends after three minutes without a picture instead.
- **Apps opened on the phone**: Android moves an app's only window to the phone when it is opened there. `AwayApps` notices that by task id, so a closed app does not count, and remembers where the app was. The car shows `OnPhonePage` in its place (the live map's card says so itself), and the Home key puts everything back: live map, full screen or split. Only apps that were visible on the car are tracked. Back on the notice shows the home page without taking them. A window that arrives on the phone still has the car's freeform mode; the Shizuku service hears about the move and makes it full screen.
- **Two styles**: `AppStyle` is One UI on Samsung phones and Material 3 Expressive on others until the user picks one. `AppTheme` and `Style` in `ui-dashboard` fill the same roles for both, so most screens do not ask which one it is; where the designs differ there is a second composable (`Expressive…`). Icons come only from `AppIcon`, which holds both drawings of each. Material's colours come from the wallpaper.
- **Motion on the car**: a car shows at most 30 pictures a second. Material's phone springs last three or four of those and look like a stutter, so the car has softer ones (`CarMotion`), moving values are read while drawing rather than in layout, and waves advance by real time in step with the display. One UI's loading dots (`OneUiLoader`) use the times and curves measured in Samsung's apps.
- **Typing**: `CarKeyboard` is the phone's keyboard on the car display, letters for the car's knob, or the keyboard on the phone with a reminder that it is for the passenger. `KnobSpeller` turns knob, pushes and taps into letters before any app sees them. Each style draws its own: `OneUiWheelPainter` a quiet dial, `ExpressiveWheelPainter` turning shapes. `KeySounds` clicks with the phone's own key sounds in One UI and with Android's in Material, in a usage that is captured for the car. The app draws `LetterWheel` itself, because the service's process has no fonts, and `CarOverlay` shows the picture, which takes no touches, so the cursor stays in the app. `TextFields` reads from `dumpsys input_method` whether a field on the car display is active. The phone's keyboard opens first then; Back closes it, and is sent only while it is visible.
- **Weather**: `WeatherSource` asks open-meteo.com every 30 minutes, if the user wants it, with the position rounded to 0.1 degrees. `WeatherCard` draws the sky in One UI and `ExpressiveWeatherCard` shapes in the wallpaper's colours, both without moving parts, because everything that moves is encoded for the car.
- **Light and dark**: `CarLook` is automatic unless the user picks one in the car settings. Automatic follows the car's `setNightMode`, else the phone. `CarUiState.dark` carries it to all windows; `CarColors` holds both palettes. Apps follow the phone's own setting. Android cuts the corners off our windows, so `CarOverlay` also puts the page's colour behind all of them, and changes it together with the windows.
- **App combinations**: a `Combo` opens two or three apps with one button in the taskbar, or from all apps for the knob. The first app gets its share of the width; two others divide the rest one above the other (`CarLayout.split`), with a second handle between them. `FavouritesActivity` lists the phone's favourite contacts and calls them after a second tap; it counts as an app under the made-up package `FAVOURITES_APP`. A music app in one of the two small places is shown as the home page's music card instead (`PlayerActivity`, `PLAYER_APP`). Contacts are never logged. Combinations are edited in the phone app (`CombosCard`).
- **Messages**: `MessageListener` sees notifications once the user allows it, and `CarMessages` picks out new messages in Android's conversation style. `AppsCarScreen` shows one at a time in `MessageAlertActivity`, reads it with `MessageReader` and answers through the app's own reply action. Messages stay in memory and are never logged. They are spoken as navigation prompts, which already reach the car and lower the music. Spoken replies are not built yet.
- **Problem reports** (beta.21): `DiagnosticLogStore` keeps session and crash logs unless *Save logs* is off. `LogRedactor` removes names, addresses and keys from every copied, shared or reported log, and `ProblemReport` opens a prefilled GitHub issue. A new log line that prints a name needs a matching pattern in `LogRedactor`.
