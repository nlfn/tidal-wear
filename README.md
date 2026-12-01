# Tidal Wear

A small Wear OS client for TIDAL, built for the Pixel Watch. Written in Kotlin with Jetpack Compose for Wear OS.

**Milestone 1 (this version):** sign in to TIDAL, then see your 10 most recently favorited albums. No playback yet.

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
3. Enable these **scopes**: `user.read` and `collection.read`.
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
3. Unzip it. Inside is `tidal-wear-0.1.0-debug.apk` (the number is the app version).

## 4. Install on the Pixel Watch with adb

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
adb install -r tidal-wear-0.1.0-debug.apk
```

The app appears on the watch as **Tidal Wear**.

If install fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, the new APK was signed with a different debug key (each CI run can use a new one). Remove the old one first:

```
adb uninstall io.github.nlfn.tidalwear
adb install tidal-wear-0.1.0-debug.apk
```

## Building locally (optional)

1. Install Android Studio.
2. Create `local.properties` in the project root (it is gitignored, never commit it) with:

   ```
   sdk.dir=C\:\\Users\\YOU\\AppData\\Local\\Android\\Sdk
   TIDAL_CLIENT_ID=your_client_id_here
   ```

3. Run `gradlew.bat assembleDebug`. The APK is in `app\build\outputs\apk\debug\`.

## Troubleshooting

- **"Phone login failed: the phone is not connected"**: the watch must be paired with your phone and the phone must be reachable over Bluetooth or Wi-Fi.
- **TIDAL shows an error about the redirect URI**: check the redirect URI in the dashboard matches the one above exactly, with no trailing slash.
- **"invalid_scope"**: enable `user.read` and `collection.read` for the app in the dashboard.
