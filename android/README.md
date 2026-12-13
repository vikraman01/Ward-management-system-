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
- Patient-linked X-ray archive: import images/videos from Android picker, store private local copies, record date/view/notes, browse serial studies chronologically, preview media from the device or Telegram, and manage local/remote copies. Archive action buttons use a narrow-screen layout and remote downloads show progress and actionable errors.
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
2. Use JDK 17 and install Android SDK 36.
3. Sync Gradle.
4. Build > Build APK(s).

GitHub Actions builds a debug APK on changes under `android/`.

## Data safety and limitations

- This is a **single-device local-storage build**. There is no automatic multi-phone synchronisation.
- Imported records are stored in app-private storage. Uninstalling the app or clearing its data removes the local database and X-ray archive.
- Export the workbook regularly and back up X-ray images separately; the workbook export does not include X-ray image files.
- Patient and investigation screens support local add/edit/delete workflows; admission/discharge and investigation changes are stored in the local workbook.
- The archive supports image/video filtering, metadata export, ZIP backup/restore, Telegram-backed remote retrieval and retry of failed uploads.
- ZIP restore is repeatable: restoring the same backup does not duplicate archive records or retain duplicate extracted media. Restore input is bounded by entry, manifest and media-size limits.
- If the local workbook or X-ray archive index is unreadable, the app preserves the original file and offers an explicit Excel, ZIP or metadata recovery route instead of silently treating it as empty.
- Metadata CSV export prefixes spreadsheet-formula-like values to reduce formula-injection risk when opened in spreadsheet software.
- The investigation tracker identifies overdue reports from expected report dates, including common date strings and Excel serial dates.
- The local workbook and archive indexes use atomic file replacement. The workbook importer rejects oversized XML entries.
- The app does not yet provide multi-user synchronisation, role-based access, audit history or encryption of the local clinical database. Treat it as a single-device utility, not a production clinical record system.
- Use synthetic data for testing until access controls, encryption, audit logging, backup and clinical validation are completed. Do not treat this initial build as a production clinical record system.


## Telegram Bot API configuration

A ready-to-copy Bot API example is provided at `android/bot-api-config.example.json`:

```json
{
  "bot_token": "123456789:REPLACE_WITH_YOUR_BOT_TOKEN",
  "bot_channel_id": "-1001234567890",
  "auto_upload": true,
  "protect_content": true,
  "include_patient_details_in_caption": false
}
```

1. Create a bot with [@BotFather](https://t.me/BotFather), copy its token into a **private copy** of the sample, and add the bot to your destination channel with permission to post.
2. Set `bot_channel_id` to the destination channel ID.
3. Import the completed JSON using Ward Manager's **Import Telegram config JSON** action.

The example contains placeholders only. The Android app encrypts imported bot credentials with Android Keystore. The real JSON file is ignored by the Android folder's Git rules; do not commit it or share it.

## Telegram media backup with Telethon

Ward Manager can run Telethon directly inside the Android APK using Chaquopy. No separate upload server is required.

### Import configuration

Use the provided `android/telethon-config.example.json` as the starting point. Make a private copy and replace the placeholders (the example JSON has the following structure):

```json
{
  "api_id": 12345678,
  "api_hash": "32_CHARACTER_API_HASH",
  "session_string": "YOUR_TELETHON_STRING_SESSION",
  "channel_id": -1001234567890,
  "auto_upload": true
}
```

- Generate API credentials from [my.telegram.org](https://my.telegram.org).
- Generate a Telethon StringSession using a trusted environment. Treat it like a password: it grants access to the Telegram account.
- Add the Telegram account to the private channel and grant it permission to post.
- Open Ward Manager → Settings → Import Telethon JSON.
- Use **Test Telegram connection** to verify the session and channel access.

The app encrypts the API ID, API hash and StringSession using AES-GCM with an Android Keystore key. The selected JSON is read in memory and is not copied into app-private storage. Remove the source JSON from shared storage after import.

### Session-string environment template

For command-line session generation or other trusted tooling, use `telegram-uploader/.env.example` as a variable-name reference. That file is for the optional **Pyrogram uploader service**, not a file that Android imports. Ward Manager's on-device Telethon integration imports the JSON format above. Do not copy a live session string into GitHub or share it; keep private `.env` and JSON copies out of version control.

### Implementation

- Telethon 1.45.0 runs in the APK through Chaquopy 16.1.0 (Python 3.11).
- Kotlin WorkManager schedules uploads and retries transient failures.
- Telegram message IDs are stored as `telethon:<message_id>` in the local archive registry.
- Downloads retrieve the corresponding message from the configured channel, even when automatic uploads are disabled.
- Telegram references are associated with stable archive record IDs; older filename-keyed references remain readable during migration.
- The implementation uses Telethon StringSession, not a plaintext SQLite session file.
- Python is restricted to the `arm64-v8a` and `x86_64` ABIs to keep the APK focused on current phones and emulators.

### Important limitations and security

- Telethon runs as a logged-in Telegram user, not as a bot. It can access anything that account can access. Use a dedicated Telegram account with access only to the intended private archive channel.
- Telegram account API credentials and StringSession are highly sensitive. Never commit real credentials or session strings to GitHub, send them in chat, or include them in logs.
- Patient identifiers and notes are excluded from Telegram captions by default. The Settings switch **Include patient details in Telegram captions** opts in to sending patient name, age, sex, IP number and notes with each upload. Image pixels and original filenames may still contain identifying information.
- Telegram's content-protection setting is not currently applied to Telethon uploads; do not assume uploaded media is protected against forwarding or saving. Bot API and Pyrogram uploads use the configured protection flag.
- Upload limits and rate limits are determined by Telegram and the account/client environment. Very large video uploads must be tested on the target device and network.
- WorkManager retries uploads, but Android may defer background work under battery/network restrictions. Keep the original local file until the app confirms upload success.
- This integration has not been tested against a real Telegram account in CI. The GitHub build can verify compilation and packaging, not live authentication or media transfer.
- Do not use identifiable patient images or records until institutional approval, access controls, retention rules and a privacy/security review are in place.

### Build

Chaquopy requires Gradle plugin repositories and an Android Gradle Plugin version supported by the selected Chaquopy release. The current project uses Chaquopy 16.1.0 and Python 3.11. Build from the `android/` directory with JDK 17.
