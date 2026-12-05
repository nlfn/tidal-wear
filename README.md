# Tidal Wear

A small Wear OS client for TIDAL, built for the Pixel Watch. Written in Kotlin with Jetpack Compose for Wear OS.

**What it does now (0.3.0):** sign in to TIDAL, see your 10 most recently favorited albums, open one, and play it (full tracks) on Bluetooth headphones with play/pause/next/previous. Playback keeps going with the screen off, and the watch's media controls and headphone buttons work.

## How login works

The watch asks your paired phone to open TIDAL's login page (Wear OS `RemoteAuthClient`). You sign in on the phone, and the phone passes the result back to the watch. The app uses OAuth Authorization Code with PKCE and only a client ID. There is no client secret anywhere in the app.

Tokens are kept in the app's private storage on the watch and refreshed automatically.

## 1. Set up the app in the TIDAL developer dashboard

1. Go to https://developer.tidal.com/dashboard and create an app (or open your existing one).
2. Add this exact **Redirect URI**:

   ```
   https://wear.googleapis.com/3p_auth/io.github.nlfn.tidalwear
   ```

   This address is fixed by Wear OS: it is always `https://wear.googleapis.com/3p_auth/` followed by the app's package name.
3. Enable these **scopes**: `user.read`, `collection.read` and `playback`.
4. Copy the app's **Client ID**. You do not need the client secret.

## 2. Add the Client ID as a GitHub secret

1. Open https://github.com/nlfn/tidal-wear/settings/secrets/actions
2. Click **New repository secret**.
3. Name: `TIDAL_CLIENT_ID`
4. Secret: paste the Client ID.
5. Click **Add secret**.
6. Go to the **Actions** tab, pick **Build debug APK**, and click **Run workflow** (or push any commit).

Without the secret the build still passes, but the app will say no client ID was set.

## 3. Download the APK

1. Open the **Actions** tab and click the latest green **Build debug APK** run.
2. Under **Artifacts**, download `tidal-wear-debug-apk`.
3. Unzip it. Inside is `tidal-wear-0.2.0-debug.apk` (the number is the app version).

## Easiest way to update: double-click `tools\update-watch.cmd`

Download `tools/update-watch.cmd` from this repo (open it on GitHub, then the download button), save it anywhere, and double-click it. It:

1. finds the newest successful build with the GitHub CLI (`gh`, signed in with `gh auth login`; Git is not needed),
2. downloads the APK,
3. asks for the watch's Wireless debugging IP:port (and remembers it in `watch-address.txt` next to the script),
4. runs `adb connect` and `adb install -r`. If the watch is not paired yet, it offers to run `adb pair`.

It looks for adb on your PATH, then in `C:\platform-tools` and `C:\Program Files\platform-tools`, and for gh on your PATH or in `C:\Program Files\GitHub CLI`.

Every build is signed with the same debug key (`app/debug.keystore`), so updates install over the old version and keep you signed in. The first update after 0.1.0 needs one uninstall because 0.1.0 used a random key; the script offers to do that.

## 4. Install on the Pixel Watch with adb (manual)

You need `adb` from Android SDK Platform Tools: https://developer.android.com/tools/releases/platform-tools

On the watch:

1. **Settings > System > About > Versions**, then tap **Build number** 7 times to enable Developer options.
2. **Settings > Developer options**: turn on **ADB debugging** and **Wireless debugging**.
3. Make sure the watch and computer are on the same Wi-Fi network.
4. In **Wireless debugging**, tap **Pair new device**. Note the pairing IP:port and the 6-digit code.

On the computer (Command Prompt or PowerShell, in the folder with `adb.exe`):

```
adb pair 192.168.1.50:41234
```

Enter the 6-digit code. Then use the IP:port shown on the main **Wireless debugging** screen (it is a different port):

```
adb connect 192.168.1.50:37099
adb devices
adb install -r tidal-wear-0.2.0-debug.apk
```

The app appears on the watch as **Tidal Wear**.

If install fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, the installed copy was signed with a different key (only 0.1.0 builds). Remove the old one first:

```
adb uninstall io.github.nlfn.tidalwear
adb install tidal-wear-0.2.0-debug.apk
```

## Building locally (optional)

1. Install Android Studio.
2. Create `local.properties` in the project root (it is gitignored, never commit it) with:

   ```
   sdk.dir=C\:\\Users\\YOU\\AppData\\Local\\Android\\Sdk
   TIDAL_CLIENT_ID=your_client_id_here
   ```

3. Run `gradlew.bat assembleDebug`. The APK is in `app\build\outputs\apk\debug\`.

## Experimental: python-tidal style playback (0.3.0)

Version 0.3.0 adds a second playback engine, a Kotlin port of the approach used by [python-tidal](https://github.com/EbbLabs/python-tidal). Switch it on the watch under **Playback settings > Engine**. The original TIDAL SDK engine stays the default and is untouched, so you can switch back at any time.

What the port does (Python cannot run on Wear OS, so the logic is rewritten in Kotlin, not embedded):

- **Login** (`DeviceAuth.kt`, from `session.py`): TIDAL's device-code login. The watch shows a short code; enter it at link.tidal.com on your phone (or tap **Open on phone**). This is a second login, separate from the phone login used for browsing.
- **Streams** (`TidalStreams.kt`, from `media.py`): calls `v1/tracks/{id}/playbackinfopostpaywall` and decodes the manifest. BTS manifests give a direct file URL; DASH (MPD) manifests are played by ExoPlayer from a `data:` URI. Encrypted streams are refused, as in python-tidal.
- **Player** (`DirectPlayback.kt`): a plain ExoPlayer behind the same media session, so the watch's media controls, the notification and headphone buttons still work. Expired stream URLs are fetched again automatically.
- **Quality**: AAC 96, AAC 320 (default) or FLAC 16-bit/44.1 kHz. Hi-res is not offered: python-tidal only gets it with its PKCE login, and it is heavy for a watch.

Setup: this engine needs a TIDAL *device* client id and secret, which are not in this repo. Add them as GitHub Actions secrets `TIDAL_DEVICE_CLIENT_ID` and `TIDAL_DEVICE_CLIENT_SECRET` (or in `local.properties` for local builds). python-tidal ships a working pair in `tidalapi/session.py` (the `client_id` and `client_secret` in `Config`).

Things to know:

- This uses TIDAL's private API, as python-tidal does. TIDAL does not support it, it can stop working without notice, and using it may break TIDAL's terms of use. Use it only with your own paid account.
- Plays made with this engine are not reported to TIDAL (the SDK engine reports them).
- python-tidal is LGPL-3.0. This code is an independent rewrite in Kotlin of its request flow, with no python-tidal code included or linked, but if you publish the app, credit python-tidal and keep the LGPL in mind.

## Troubleshooting

To send a log, double-click `tools\collect-log.cmd`, tap Play on the watch when it says so, and upload the file it saves on your Desktop.


- **"Phone login failed: the phone is not connected"**: the watch must be paired with your phone and the phone must be reachable over Bluetooth or Wi-Fi.
- **TIDAL shows an error about the redirect URI**: check the redirect URI in the dashboard matches the one above exactly, with no trailing slash.
- **"invalid_scope"**: enable `user.read`, `collection.read` and `playback` for the app in the dashboard.
- **Asked to sign in again after an update**: expected when the app needs a new permission (0.2.0 added `playback`).
- **"No headphones"**: pair Bluetooth headphones in the watch's Bluetooth settings. "Play" on that screen tries the watch speaker instead, which Wear OS may not allow for music.
