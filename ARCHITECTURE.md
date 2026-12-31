# Architecture and phase plan

An Android phone acts as the *phone side* of wireless CarPlay and shows a car head unit whatever a `DisplaySource` draws.

## Modules

```
open-carplay-sender/
├── core-protocol/       Pure JVM. Wire formats, crypto, pairing, iAP2, RTSP session, video stream, HID
├── android-transport/   Bluetooth RFCOMM, Wi-Fi Direct / access point, discovery, H.264 encoder, key storage
├── display-common/      Head-unit HID input -> Android MotionEvent / KeyEvent, shared by all display sources
├── shizuku-display/     Runs real apps on a virtual display with shell privileges, through Shizuku
├── ui-dashboard/        Fallback DisplaySource: our own Compose dashboard, needs no privileges
├── ui-car-launcher/     Samsung Auto-style sidebar, home, all apps and settings, shown on the Shizuku display
└── app/                 Phone UI, foreground service, the car screen's host (AppsCarScreen), on-phone preview
```

```
app              -> android-transport, shizuku-display, ui-dashboard, ui-car-launcher, core-protocol
shizuku-display  -> display-common, core-protocol
ui-car-launcher  -> ui-dashboard (One UI theme only)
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

Findings from the proof of concept on a Galaxy S25 Ultra (Android 17, One UI 9):

- A display whose surface is `null` is turned **off** and its apps pause. The encoder surface must stay attached for the whole session.
- The keyboard opens on the phone unless the display's IME policy is set to *local*. With it, the keyboard follows whichever display was touched last.
- Apps keep running on the car display while the phone is on another app, locked, or asleep. Car touches do not wake the phone.
- An app can be given exact window bounds (freeform), including beside a sidebar, without a title bar.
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

The sidebar and the content are two activities in two windows that never overlap; apps open in windows with the content's bounds. The launcher only draws and asks: `AppsCarScreen` in `app` implements `CarLauncherHost` and does the work through the Shizuku service. The activities are exported, because the shell starts them, but guarded by a permission that only the system and the shell hold.

In split screen a third window of ours fills the gap between the apps: the handle. While it is dragged it covers both apps and shows their icons; the apps are resized once, on release. It snaps to the middle, keeps each app at 25% or more, and closes an app when dragged to its edge. Tall screens stack the apps.

The assistant button and the car's voice button start the phone's assistant listening via `SearchManager.launchAssist(invocation_type = 6)` (with `ACTION_VOICE_COMMAND` as fallback), because Google's `HandsFreeActivity` refuses `ACTION_VOICE_COMMAND` when no Bluetooth HFP headset is connected. When the assistant opens an Activity window (such as Gemini's `FloatyActivity`) on the phone, it is moved to the car display and given freeform bounds so Android keeps it above full-screen windows; if it handles the turn inside its `VoiceInteractionSession`, audio and microphone still route over CarPlay. Not tested yet with the phone locked.

The knob turns within a window; nudging it left or right moves between the sidebar and the apps. The car's Home button shows the home page, and pressing Home again while already on the home page toggles focus between the sidebar and the home cards so rotary-only controllers without sideways nudge can reach the sidebar.

Built so far: everything in the table below except the live map and signal strength. The brief card shows the date, or the next calendar event if the user allows it.

Modelled on Samsung Auto. Measured from 1920x1080 screenshots; use fractions, because car screens vary.

| Part | Samsung Auto | How we build it |
|---|---|---|
| Sidebar | 13% wide, full height: clock, battery and signal, assistant, map, music, settings, home / all-apps toggle. The active app's icon is larger | Our own window at the display's left edge |
| Open app | Fills the rest of the screen beside the sidebar | Freeform window at those bounds. Proven with Google Maps: exact fit, no title bar |
| Home | Map card (about 57% of the content width), brief card and music card stacked beside it, large rounded corners, dark blue gradient | Compose. Music card from the active media session |
| Map card | Live map with Home / Office shortcuts | Start with shortcuts on a still image; a live map needs a second app window placed over the card, whose corners may stay square |
| All apps | Five large icons per row, labels below, user-managed list | Compose grid of the user's chosen apps |
| Settings | Rounded cards, 48dp+ rows, blue switches and sliders | Compose, One UI tokens |

The bottom bar in the screenshots is DeX's taskbar around Samsung Auto, not part of it.

Not reproducible: Samsung's brief ("Now Brief") and other private services have no public interface; that card shows weather or calendar instead. Samsung's wallpaper and artwork are not copied. App icons come from the installed apps, so on a Galaxy phone they look the same.

## Phases

| Phase | Content | State |
|---|---|---|
| 1 | Protocol core and tests | Done |
| 2 | Session client, video, touch, dashboard, Bluetooth bootstrap | Done, tested against DiPlay on a tablet |
| 3 | Shizuku virtual display proof of concept, previewed on the phone | Done |
| 4 | Feed the Shizuku display into the CarPlay encoder; `ui-car-launcher` with dock, switcher, split screen and knob focus; automatic fallback | Done, tested against DiPlay on a tablet |
| 5 | Audio: media, navigation prompts, microphone/assistant, VoIP readiness | Done, tested against DiPlay on a tablet (media AAC-LC, Maps prompts Opus, Gemini mic via `r_submix`) |
| 6 | Real head units: Mini/BMW NBT Evo & EntryNav2 protocol gaps, pairing mode, iAP2 over Wi-Fi | Implemented & unit-tested; not yet tested in the car (legacy MFi-SAP still unbuilt if older units need it) |

## Car audio (`CarAudioController` & `CarAudioBridge`)

Audio uses AirPlay RTP/ChaCha20-Poly1305 encrypted streams negotiated per channel (`SETUP` / per-stream `TEARDOWN`) alongside `AudioPolicy` dynamic mixes registered inside the Shizuku shell process (`CarAudioBridge`):

- **Media (type 102, AAC-LC 48 kHz stereo)**: `ROUTE_FLAG_LOOP_BACK` mix capturing media/game/unknown usages, ducked automatically via `duckAudio` / `unduckAudio` when prompts play.
- **Navigation prompts (type 101, Opus 48 kHz mono)**: `ROUTE_FLAG_LOOP_BACK` mix capturing `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE` and `USAGE_ASSISTANT` with clean per-stream `TEARDOWN` between prompts while video stays alive.
- **Assistant & car microphone (type 100, `speechRecognition` Opus 48 kHz mono)**: bidirectional stream with `MIX_ROLE_INJECTOR` (`r_submix`) routing the car's microphone directly into the assistant's `AUDIO_SOURCE_VOICE_RECOGNITION`. Requires `Binder.clearCallingIdentity()`, a shell-identity `Context`, Android 17 `setPersistent(true)` on the `AudioMix`, and a 100 ms silence keep-alive while idle.
- **Cellular calls**: intentionally left on the car's Bluetooth HFP / phone; `CarAudioController` backs off during `MODE_IN_CALL`.

## Mini Countryman (F60) and related BMW head units

Researched and implemented, not yet tested in the car. Another Android sender works on a 2019 BMW with the same head unit family (NBT Evo), so it is realistic. The phone needs no Apple certificate; the car proves itself. Status of the nine gaps:

1. **Done** — `Iap2Bootstrap` continues after `0x5703` if `0x4301` does not arrive within 3 s, falling back to the network gateway and port 7000.
2. **Done** — `"Pair a new car"` mode advertises the `"Wireless iAP"` RFCOMM SDP record (`acceptAny`) while requesting Android Bluetooth discoverability (`ACTION_REQUEST_DISCOVERABLE`, 300 s) so the car recognises the phone as a CarPlay device during pairing.
3. **Done** — Encrypted iAP2 over Wi-Fi (AirPlay DataStream `type = 130` with `clientTypeUUID = E9459FD0-BCAD-4C45-820F-1E72447EF2F2`, HAP framing over `mediaOutput`/`mediaInput` keys, running `Iap2Tunnel` keep-alive). Gracefully skipped when a receiver (such as DiPlay) declines or omits `dataPort`.
4. **Done** — `"Wait for car to connect"` listen-only Bluetooth toggle in the phone UI, plus a 2.5 s head-start for the car before dialling when the toggle is off.
5. **Done** — Initial `modesChanged` claiming screen ownership on session start, plus `changeModes` / `modesChanged` handling for audio and assistant turns.
6. **Partially done** — `_carplay-ctrl._tcp` mDNS discovery added alongside `_airplay._tcp`. UDP keep-alive remains unbuilt until proven necessary in a car.
7. **Done** — `Iap2DeviceLink` re-negotiates and answers repeated `SYN` packets with `SYN+ACK` (EntryNav2).
8. **Done** — Media, navigation prompts, and assistant/microphone audio (Phase 5).
9. **Done** — 1280×480 layout fits cleanly (166 px sidebar, 50.4 dp icons), and pressing `HOME` while already on the home page toggles focus between the sidebar and home cards for rotary-only knobs without sideways nudge.

## Beta Release Updates (`v0.2.0-beta.1`)

- **Live embedded Home map**: On landscape car displays, `AppsCarScreen` splits the content region into non-overlapping left live map (57%) and right Home widget column (43%: Brief, compact Home/Work quick nav, and Music controls) so interacting with widgets never occludes the map.
- **Tap-to-swap split handle**: Tapping `SplitHandleActivity` raises it above both live split apps (`setFocusedTask` + `resizeTask`) and displays a centered One UI swap pill (`⇄`) overlaying both panes; tapping outside dismisses cleanly and dragging continues to resize/close panes.
- **Voice/Gemini audio smoothness**: Cached UDP `InetAddress` resolution, phase-continuous inaudible keep-alive, hardware-clock-paced forwarding from `runPromptLoop`, non-blocking `SPEECH_SPEAKING` mode transitions, start-chime filtering, and `VOICE_LATENCY_MS = 240` for Wi-Fi Direct jitter resilience.
- **In-app beta auto-updater**: `AppUpdater` + `UpdateCheckWorker` check GitHub Releases (`/releases?per_page=10`, supporting beta prerelease tags) every 24 hours and on demand, post background notifications, and download + launch the APK installer via `FileProvider`.
