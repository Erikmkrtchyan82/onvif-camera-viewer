# ONVIF Camera Viewer (Android)

A small, ad-free Android app for watching ONVIF/RTSP IP cameras on your home network,
with pan/tilt control. It's a lightweight replacement for iCSee/XMEye for everyday
viewing: no cloud account, no P2P relay, no ads. The phone talks directly to the camera.

Tested on a Samsung Galaxy phone with an XM530V200 (`X2-WQ-BL`) PTZ camera. It uses
ONVIF on port **8899**, not the proprietary DVRIP protocol on 34567.

## Features

- **Find cameras on your network.** Runs ONVIF WS-Discovery and, at the same time, checks every
  address on your Wi-Fi subnet. Tap a result and Add camera opens with the IP and port filled in.
- **Add, edit and delete cameras.** Fields: IP, ONVIF port (default 8899), username, password,
  connection timeout, and an optional RTSP-over-TCP switch.
- **Test connection.** Shows manufacturer, model and serial. Errors say whether the camera was
  **unreachable** (wrong IP/port, camera off, VPN down) or **rejected the login**.
- **Camera list** with online/offline status for each camera.
- **Live view** through libVLC, with play/pause, reconnect, fullscreen (landscape) and a quality
  picker when the camera has several stream profiles. A fresh stream URL is requested on every
  connect. Video stops when the app goes to the background and starts again when you return.
- **Pan/tilt.** An 8-way pad: hold an arrow to move, let go to stop. It is hidden if the camera
  has no PTZ motors.

## Install

Pick the APK that matches your phone:

| APK | For |
|---|---|
| `app-arm64-v8a-debug.apk` | nearly all modern phones |
| `app-armeabi-v7a-debug.apk` | older 32-bit phones |
| `app-x86_64-debug.apk` | emulators |

Install over USB or wireless debugging:

```powershell
adb install -r app\build\outputs\apk\debug\app-arm64-v8a-debug.apk
```

## Build

Requires JDK 17 and the Android SDK (platform 35). Tell Gradle where the SDK is, either with
`sdk.dir=...` in `local.properties` or with `ANDROID_HOME`.

```powershell
.\gradlew.bat testDebugUnitTest   # unit tests: digest, SOAP parsing, errors, discovery
.\gradlew.bat assembleDebug       # -> app/build/outputs/apk/debug/app-<abi>-debug.apk
```

On macOS/Linux, use `./gradlew`.

## Remote access (outside your home)

Use **Tailscale**, not port forwarding. This camera family has a long history of being
hijacked when exposed to the internet.

1. Run Tailscale on an always-on device on the camera's LAN, set up as a **subnet router**
   that advertises your LAN (for example `192.168.1.0/24`).
2. Install Tailscale on your phone and sign in to the same tailnet.
3. Nothing changes in the app: it keeps using the camera's normal LAN IP. For a slow mobile
   connection, raise the camera's **connection timeout**. If video stutters, turn on
   **Stream over TCP**.

Network scanning only works on your home Wi-Fi. It skips VPN and mobile-data networks.

## How it works

| Piece | File |
|---|---|
| WS-Security `PasswordDigest`: `Base64(SHA1(nonce + created + password))` | `onvif/WsSecurity.kt` |
| SOAP 1.2 over OkHttp: `GetDeviceInformation`, `GetProfiles`, `GetStreamUri`, PTZ `GetNodes` / `ContinuousMove` / `Stop` / `GetStatus` | `onvif/OnvifClient.kt` |
| Prefix-agnostic XML parsing, typed errors | `onvif/Xml.kt`, `onvif/OnvifModels.kt` |
| Camera discovery: WS-Discovery multicast probe and subnet scan | `onvif/Discovery.kt` |
| Saved cameras (DataStore) | `data/CameraRepository.kt`, `data/Camera.kt` |
| Passwords (Android Keystore-backed `EncryptedSharedPreferences`) | `data/SecretStore.kt` |
| libVLC wrapper, including surface detach/re-attach across background | `player/VlcPlayerHolder.kt` |
| Screens | `ui/CameraListScreen.kt`, `ui/DiscoveryScreen.kt`, `ui/AddCameraScreen.kt`, `ui/LiveViewScreen.kt`, `ui/PtzPad.kt` |

All paths are under `app/src/main/java/com/onvifviewer/`.

**Discovery.** The app sends a WS-Discovery probe on the Wi-Fi interface, using a multicast
lock. In parallel it checks ports 8899, 80, 8000 and 8080 on every address of the /24 subnet.
Each hit is confirmed with an unauthenticated `GetSystemDateAndTime` call, which ONVIF allows
without credentials, so a router's web page is never reported as a camera.

**PTZ.** A held arrow sends `ContinuousMove` again every 3 seconds, so the camera's own
5-second timeout never stops it while you hold. A hold also stops by itself after 30 seconds.
`Stop` is sent on release, when the app goes to the background, and when you leave the screen.
Commands are sent one at a time, so a `Stop` can never arrive before its `Move`.

Camera-specific notes for the XM530: the pan axis is reversed compared with the ONVIF
convention, and the app accounts for this (`LEFT`/`RIGHT` in `PtzPad.kt`). The motor runs at a
single speed, so the app sends a fixed velocity. The camera reports zoom support but its zoom
does nothing, so there are no zoom controls.

**Security.** Passwords are never stored in plain text. The repo contains no credentials.
`allowBackup` is off because the Keystore key does not survive a backup restore. Plain
`http`/RTSP is allowed only because LAN cameras don't speak TLS.

## Not done yet

- PTZ presets (`SetPreset` / `GotoPreset`)
- Snapshots (`GetSnapshotUri`)
- A grid view showing several cameras at once
- Cameras that only speak DVRIP (port 34567)
