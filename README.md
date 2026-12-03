# Frigate for Android

An Android app that opens your [Frigate NVR](https://frigate.video) web UI full screen.
It shows Frigate's own interface, so it looks and behaves exactly like the website and stays
current with every Frigate release. The app adds the things a browser tab can't do well:

- **Self-signed certificates.** Frigate's default HTTPS port (8971) uses a certificate it made
  itself. The app shows that certificate's fingerprint once, remembers your answer, and warns you
  if the certificate ever changes.
- **Stays logged in** across restarts.
- **Real fullscreen** for live and recorded video, plus the Android back gesture.
- **Status bar colours** that follow Frigate's light or dark theme.
- **Downloads** (snapshots, clips, exports) go to the phone's Downloads folder.
- **Updates itself** from this repo's releases.
- **"Forgot password?"** under Frigate's login form. Frigate has no password reset of its own; the
  link opens a reset page served on port 8090 of the same host (blink-relay), which emails a
  one-time link to the address on file for that user.
- **Alert notifications** (e.g. "Person at Porch") pushed by the
  server: blink-relay on the same host sends each Frigate alert through Firebase Cloud
  Messaging, so the app keeps no connection open and costs no battery while idle. After you
  log in, the app signs up with the relay over HTTPS on port 8091 (Frigate's own certificate,
  checked against the pinned one) with your Frigate login; only Frigate users get alerts.
  Tapping a notification opens that alert. "Sign out" in Server settings stops them.
- **"Who is this?" labelling game** (optional): when the server offers one, an entry appears at
  the top of Frigate's menu. It shows photos of people the cameras saw, one at a time, with big
  buttons (or swipes) for the answers, to help train a Frigate classification model. The app
  holds no names: the answers, their colours and directions all come from the server.

## Install

1. On the phone, download the latest `frigate-x.y.z.apk` from
   [Releases](https://github.com/kichappa/frigate-android/releases/latest).
2. Open it. When Android asks, allow your browser or file manager to install apps.
3. Enter the address you use for Frigate in a browser, e.g. `https://192.168.1.10:8971`.
4. Tap **Trust** for Frigate's certificate, then log in as usual.

To change the server later, long-press the app icon and choose **Server**.

## Updates

At every launch the app checks the latest release here. If it's newer, it offers to download
and install it. The first update asks you once to allow "Install unknown apps" for Frigate.

## Building

You need JDK 17 and the Android SDK (platform 35).

```powershell
.\build.ps1                      # debug APK, app\build\outputs\apk\debug\
.\release.ps1 1.0.1 "Notes"      # signed release: bump, build, tag, push, GitHub release
```

Releases are signed with a key that stays out of git: `keystore.properties` in the project root
points to it (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`). Every release must use
the same key, or installed apps refuse the update.

Push notifications need `app/google-services.json` from your own Firebase project (Android
app `app.frigate.shell`); it is also kept out of git, and without it the app builds without
push. Its values are identifiers, not secrets: the sending key lives only on the server. Lock
the project's Android API key to this package and your signing certificate's SHA-1, and to
the FCM Registration and Firebase Installations APIs.
