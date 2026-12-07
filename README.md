# Glyph

Glyph is a small personal Android reader. Open it, see your books, tap one, and continue exactly where you stopped. Books live in a Google Drive folder and are synced down to the phone. PDF is the main format; EPUB is also supported.

- Library screen with a purple pixel-art look.
- PDF and EPUB readers that remember your position.
- Plain black reading screen with white text. A centre tap toggles a bottom panel: title, page x of y, chapter, pages left, and a slider.
- PDF text pages are inverted to white-on-black; picture pages keep their colour.
- Read-only Google Drive sync: the app never changes or deletes anything on Drive.
- No backend and no embedded secrets.

It is deliberately minimal: no stats, tabs, favourites, recommendations, or theme and font-size controls.

## Status

A personal project. It is not on the Play Store.

## Build

Requirements:

- JDK 17 or newer (the code targets Java 17)
- Android SDK with platform 37 (`compileSdk = 37`)
- Gradle 9.6.1 (the included wrapper downloads it)
- Android Gradle Plugin 9.5.0, Kotlin 2.4.21
- Runs on Android 9 (`minSdk = 28`); `targetSdk = 36`

```
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/`.

## Google Drive setup

Sync needs a Google Cloud project of your own. Nothing is shipped with the repo.

1. In Google Cloud Console, create a project and enable the Google Drive API.
2. Configure the OAuth consent screen and add your Google account as a test user.
3. Create an OAuth client of type Android, with package name `app.glyph` and the SHA-1 of the key you sign the build with (for debug builds, your debug keystore).
4. In Google Drive, create a folder named `Glyph Storage` in My Drive and put your PDF and EPUB files in it (top level of the folder only).

The app requests a single scope, `https://www.googleapis.com/auth/drive.readonly`. It uses Google's on-device authorization (Play services) to get an access token, and only reads from Drive over HTTPS. It requests no other scopes, and the app declares only the INTERNET and ACCESS_NETWORK_STATE permissions.

## Project layout

- `app/src/main/java/app/glyph/library/` - library screen, importing books, file naming
- `app/src/main/java/app/glyph/reader/pdf/` - PDF reader and page scanning (text vs picture pages)
- `app/src/main/java/app/glyph/reader/epub/` - EPUB reader (Readium)
- `app/src/main/java/app/glyph/reader/Chrome.kt` - shared reader UI
- `app/src/main/java/app/glyph/sync/` - Drive access, sync planning and sync
- `app/src/main/java/app/glyph/data/` - Room database (books, reading position)
- `assets/` - artwork: `source/` originals, `processed/` pixel-art outputs, and `tools/process_assets.py`, the script that processes them (Python with Pillow and numpy)

## Credits and licensing

- Font: Pixelify Sans, under the SIL Open Font License 1.1. See `OFL-PixelifySans.txt`.
- Artwork: by the repository owner.
- Code: there is no license file. All rights reserved.
