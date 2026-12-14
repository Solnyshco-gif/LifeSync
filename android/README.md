# LifeSync for Android (client v0.2.0)

Back up selected Android files, photos, videos or a folder to a LifeSync server (including an old Android phone running the Python server). Android 8 or newer. The current client uses the system document picker, not broad access to the gallery. **This is an experimental client, not a native server replacement.**

## Install

Open the repository's **Actions > Android**, select a successful recent run, and download the **LifeSync-Android-debug** artifact. Extract the ZIP and install the APK on your Android device. The debug build is for testing only; Android normally asks for installation permission for the app opening the APK. A release-signed build is planned. Debug signatures can differ between CI runs, so updates may require uninstalling the previous app (which clears its local settings and history).

## Connect and back up

1. Run the LifeSync server on the old phone or computer (see the root README).
2. Start the Android app and enter the HTTPS origin and the server's access key. The certificate must be valid and trusted by Android and cover the address or hostname used. Explicit HTTP opt-in is limited to private IPv4 addresses and is only for isolated test networks. HTTP exposes your key and file data to network observers.
3. Tap **Save server settings**.
4. Tap **Select files or photos** for manual upload; or choose a folder, such as DCIM or Pictures, using the system picker.
5. For automatic backups, enable the hourly option. The job runs on unmetered networks and when battery/storage conditions permit; Android can delay it. **Back up now** queues an on-demand job, also on an unmetered network.
6. Inspect the server web UI to verify the backup. Keep another independent copy of important data.

The key is encrypted in app-private storage using Android Keystore. HTTPS uses normal platform trust and does not bypass certificate checks. HTTP redirects are not followed. The client stages and hashes each upload, checking the SHA-256 returned by the server. Identical file bytes are deduplicated by the server. The server's per-run access key changes on restart, so update it after restarting.

The selected folder and permission are retained across app restarts. File metadata (URI, name, size and modified time) is used to skip previously backed-up folder items when available; if your server's data is lost, choose **Rescan all selected folder files**. Files larger than 512 MiB are unsupported. A temporary copy is needed for each upload, so the phone requires available storage. Folder jobs scan recursively; files inaccessible to the picker cannot be backed up. Automatic backup is not immediate real-time synchronization. Files are not deleted on either device by this client.

## Build from source

Open the `android/` directory in Android Studio, or use JDK 17, Gradle 8.9 and Android SDK 35:

```sh
cd android
gradle :app:assembleDebug :app:lintDebug
```

The APK is at `app/build/outputs/apk/debug/app-debug.apk`.

## Status

The client is at an early stage. Actual Android-device testing, restore UI, multi-device accounts, progress per file, durable server identity, resumable downloads/uploads, release signing and a native Android server are future work. Do not expose the experimental server to the public Internet.
