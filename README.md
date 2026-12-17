# ONVIF Camera Viewer (Android)

A small, ad-free Android app that connects **directly** to ONVIF/RTSP IP cameras on
your network and shows their live feed, with pan/tilt/zoom controls. It replaces
iCSee/XMEye for everyday viewing: no cloud account, no P2P relay, no ads.

Built and tested against an XM530V200 (`X2-WQ-BL`) camera. It uses ONVIF on port **8899**,
not the proprietary DVRIP protocol on 34567.

## Features (MVP)

- **Add/edit/delete cameras**: IP, ONVIF port (default 8899), username, password,
  connection timeout, optional RTSP-over-TCP.
- **Test connection**: `GetDeviceInformation` shows manufacturer, model and serial. Errors
  say whether the camera was unreachable (wrong IP/port, camera off, tailnet down) or
  turned down the login (SOAP Fault).
- **Camera list** with online/offline status, checked with a quick `GetDeviceInformation`.
- **Live view**: `GetProfiles` → `GetStreamUri` → libVLC. Includes play/pause, reconnect,
  fullscreen (landscape), and a quality picker when the camera has more than one profile.
  The stream URI is fetched again on every (re)connect.
- **PTZ**: an 8-way pad and zoom in/out. Press sends `ContinuousMove`, release sends `Stop`.
  The controls are hidden when `GetNodes` finds no PTZ node.

## How it works

| Piece | File |
|---|---|
| WS-Security `PasswordDigest` (`Base64(SHA1(nonce + created + password))`) | `app/src/main/java/com/onvifviewer/onvif/WsSecurity.kt` |
| SOAP 1.2 calls over OkHttp, response parsing, error classification | `onvif/OnvifClient.kt`, `onvif/Xml.kt`, `onvif/OnvifModels.kt` |
| Saved cameras (DataStore, JSON) | `data/CameraRepository.kt`, `data/Camera.kt` |
| Passwords (Keystore-backed `EncryptedSharedPreferences`) | `data/SecretStore.kt` |
| libVLC wrapper | `player/VlcPlayerHolder.kt` |
| Screens | `ui/CameraListScreen.kt`, `ui/AddCameraScreen.kt`, `ui/LiveViewScreen.kt`, `ui/PtzPad.kt` |

PTZ safety: while a button is held, the move is sent again every 3 s, so long holds last
longer than the camera's own `PT5S` timeout. A hold stops by itself after 30 s. `Stop` is also
sent when the app goes to the background or you leave the screen. PTZ commands are sent one
at a time, so a `Stop` can never arrive before the `Move` it follows.

Passwords are never stored in plain text and never put in the repo.
`allowBackup` is off because the Keystore key doesn't survive a backup restore.

## Remote access

Use **Tailscale**, not port forwarding. Run Tailscale as a subnet router on an always-on
device on the camera's LAN (for example, advertise `192.168.27.0/24`), and install Tailscale
on the phone. The app keeps using the camera's normal LAN IP. For remote use, raise the
camera's *connection timeout* and, if video stutters, turn on *Stream over TCP*.

## Build

Requirements: JDK 17 and the Android SDK (platform 35, build-tools). Put the SDK path in
`local.properties` (`sdk.dir=...`) or set `ANDROID_HOME`.

```powershell
.\gradlew.bat testDebugUnitTest   # ONVIF client unit tests (digest vector, parsing, errors)
.\gradlew.bat assembleDebug       # -> app/build/outputs/apk/debug/app-<abi>-debug.apk (one per ABI)
adb install -r app\build\outputs\apk\debug\app-arm64-v8a-debug.apk   # most modern phones
```

## Still to verify on real hardware

The spec says the SOAP templates and digest are confirmed against the real camera, but
`ContinuousMove`/`Stop` were never fired live. Try the PTZ pad on the camera and check that it
moves and stops when you let go.

## Not in MVP (stretch goals)

WS-Discovery auto-find, PTZ presets, snapshots (`GetSnapshotUri`), multi-camera grid,
DVRIP-only cameras.
