# Plinket for Android

Plinket is a native Kotlin and Compose client for Navidrome and compatible Subsonic servers. The Android app uses the same server as the Apple clients.

Sign in with a server, username and password. Addresses default to HTTPS and may include a path prefix. Private IP addresses, single-label hosts and `.local` names also support explicit HTTP on trusted local networks. Authenticated requests use a fresh Subsonic token and salt and do not follow redirects. Use the final server address.

## Listening

- Albums offers local sorting and combined filters for genre, mood, minimum rating and favorites. Artists opens an indexed discography. Playlists, Favorites, Downloads and Search have separate navigation histories.
- Tap the mini player for Now Playing, artist and album links, output selection, seeking, shuffle, repeat and the queue. A song’s menu can add it next or at the end. Move, remove or jump to upcoming songs in Queue.
- A Media3 library service keeps playback running in the background. The same session supplies Android media controls and the Android Auto catalog. The queue, current song, position, shuffle order and repeat mode are restored paused on relaunch. Listening time controls scrobbling. Pending submissions are stored per account.
- Settings controls downloads, metered networks, original files or server-transcoded Opus and MP3, and storage. Transfers run while Plinket is active. Completed downloads survive sign-out and are only available to that same server and user. Delete them from Settings before signing out if you want to free space.
- Android Keystore protects saved login details. Account files live in private storage excluded from backup. Signing out clears the login, queue and cached library.
- Settings → About Plinket includes release notes, privacy information and optional problem reports. Reports send the entered text, up to three re-encoded images, versions and locale to the developer’s private GitHub inbox through the Plinket HTTPS relay. The Android app has no GitHub credential.

## Build

Open this directory in Android Studio or use JDK 21, the Android SDK with platform 36, and the Gradle wrapper. Set `ANDROID_HOME` to the SDK location or use Android Studio’s local properties. The debug application ID is `nu.fourz.plinket.debug`.

```sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug
adb devices -l
adb -s "$SERIAL" install -r -t app/build/outputs/apk/debug/app-debug.apk
```

Set `SERIAL` to the intended device from the ADB list. For a paired wireless device, connect first with `adb connect HOST:PORT` using the connection address displayed under Wireless debugging.

## Tablet checks

Prepare the [sample library](../README.md#app-store-art) for cover art and run the sample server from the repository root in a separate terminal. Its audio is silent.

```sh
python3 scripts/sample-library/server.py --port 14533
```

Use a signed-out debug app and an unlocked tablet. Run the two phases from this Android directory. The first uses synthetic credentials and leaves a sample download and paused queue. The second runs in a new process with the server tunnel removed, checks offline playback, deletes the sample downloads and signs out. Neither sends a report.

```sh
adb -s "$SERIAL" install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s "$SERIAL" reverse --no-rebind tcp:14533 tcp:14533
runner=nu.fourz.plinket.debug.test/androidx.test.runner.AndroidJUnitRunner
testClass=nu.fourz.plinket.AlbumPlaybackTest
adb -s "$SERIAL" shell am instrument -w -e class "${testClass}#browsePlayAndDownload" -e samplePort 14533 "$runner"
adb -s "$SERIAL" reverse --remove tcp:14533
adb -s "$SERIAL" shell am instrument -w -e class "${testClass}#coldStartOfflineAndSignOut" -e offline true -e samplePort 14533 "$runner"
```

## Distribution

The [website](https://plinket.4z.nu/) distributes `nu.fourz.plinket.direct` for Android 9 and later. Download and open the newer APK to update in place. The Google Play app uses `nu.fourz.plinket` and stores its login and downloads separately.

Build the website APK with `./gradlew :app:assembleDirect :app:testDirectUnitTest :app:lintDirect`. Sign `app/build/outputs/apk/direct/app-direct-unsigned.apk` with the existing Plinket upload key using `apksigner`. Keep the key outside the repository. For updates, increase the version code and use the same signing certificate. Verify the signature and test installation before publishing the versioned APK and its SHA-256 on GitHub Releases. Update the download link in the private website repository once the asset is public.

`./gradlew :app:bundleRelease` produces the unsigned Play bundle. Test the release on a phone and with physical Bluetooth and Android Auto hardware. A MediaBrowser instrumentation check only exercises the on-device service.
