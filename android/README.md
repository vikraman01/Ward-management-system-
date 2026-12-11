# Ward Manager Android app

Native Android application (Kotlin + Jetpack Compose) for a **single-device, offline Ward Management workflow**.

## Data architecture

- Excel `.xlsx` is the import/export interchange format.
- The app imports worksheet data into a private local JSON-backed database in app storage.
- Ward screens read from the local database; no network connection is required.
- Export creates a new Excel workbook containing the locally stored worksheets and rows.
- Original worksheet names and column headers are retained where possible.
- X-ray images remain in the app-private `xray_archive/` directory and are not embedded in the Excel workbook.

## Current app modules

- Home dashboard with inpatient and pending-report counts
- Patient register with search and ward filtering
- Investigation tracker with search and status display
- Current census view
- Ward distribution report view
- Patient-linked X-ray archive: import images from Android picker, store private local copies, record date/view/notes, browse serial studies chronologically, preview and delete
- Excel import and export through Android's system document picker
- Persistent local workbook data between app launches

## Import / export workflow

1. Open **Settings** in Ward Manager.
2. Choose **Import Excel workbook** and select an `.xlsx` file.
3. The app reads all accessible worksheets and stores their rows locally.
4. Use the app offline. The imported workbook is not modified in place.
5. Choose **Export Excel workbook** to create a new `.xlsx` backup.

The XLSX reader supports ordinary worksheet cell values, shared strings and inline strings. Export writes plain cell values as inline strings. Formatting, formulas, charts, macros, comments, images and Excel tables are not preserved. Formula cells are imported using their cached displayed value when present.

## Expected worksheet names

The app currently maps these known worksheet names when present:

- `Ward_Census_Master` or fallback `Patient_Register`: patient register / census
- `Master_Log` or fallback `Investigations`: investigation and task tracker

Other worksheets are retained during import/export, even if they are not yet shown in a dedicated screen. Column names are used as supplied; the app does not rename the user's headers.

## Build

1. Open the `android/` directory in Android Studio (Koala or newer).
2. Use JDK 17 and install Android SDK 35.
3. Sync Gradle.
4. Build > Build APK(s).

GitHub Actions builds a debug APK on changes under `android/`.

## Data safety and limitations

- This is a **single-device local-storage build**. There is no automatic multi-phone synchronisation.
- Imported records are stored in app-private storage. Uninstalling the app or clearing its data removes the local database and X-ray archive.
- Export the workbook regularly and back up X-ray images separately; the workbook export does not include X-ray image files.
- The current screens are primarily read-focused. Full patient CRUD, admission/discharge workflows, investigation status editing, audit history, encrypted backup/restore and in-app report generation remain follow-up implementation work.
- Use synthetic data for testing until access controls, encryption, audit logging, backup and clinical validation are completed. Do not treat this initial build as a production clinical record system.


## Large CXR / CT uploads with Pyrogram

The X-ray archive can route files larger than 50 MB through the optional Python service in `../telegram-uploader/`. Smaller files continue to use the existing Telegram Bot API when bot credentials are configured.

1. Deploy the Pyrogram uploader behind HTTPS. Follow `telegram-uploader/README.md`.
2. Keep the Pyrogram `session_string`, API hash and channel credentials in the backend's private `telegram-uploader/config.json`; never place them in the APK or commit them.
3. Import a Telegram config JSON into the app containing the existing Bot API fields (if used) and a `pyrogram_backend` object with `base_url` and `api_key`.
4. The app encrypts the backend URL and API key using Android Keystore. Pyrogram message references are stored in the local archive and are downloaded through the authenticated backend.

The service must be deployed and configured before large-file uploads can work. Do not use real patient identifiers or clinical images until institutional approval and a security review are complete.
