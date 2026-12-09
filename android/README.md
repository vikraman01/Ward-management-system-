# Ward Manager Android app

Native Android application (Kotlin + Jetpack Compose) for the Ward Management System. It reads the existing Google Sheets workbook through a Google Apps Script Web App API.

## Current app modules
- Home dashboard with inpatient and pending-report counts
- Patient register with search and ward filtering
- Investigation tracker with search and status display
- Current census view
- Ward distribution report view
- Offline patient-linked X-ray archive: import images from the Android picker, store private local copies, record date/view/notes, browse serial studies chronologically, preview and delete
- Configurable Apps Script URL and access token

## Build
1. Open the `android/` directory in Android Studio (Koala or newer).
2. Use JDK 17 and install Android SDK 35.
3. Sync Gradle.
4. Build > Build APK(s).

## Connect Google Sheets
1. Open the spreadsheet linked to the existing Ward Management System.
2. In Extensions > Apps Script, add the contents of `backend/AndroidApi.gs`.
3. In Apps Script Project Settings > Script properties, add `WARD_APP_TOKEN` with a long random value.
4. Deploy > New deployment > Web app. Execute as the spreadsheet owner; restrict access to the intended users/organization wherever possible.
5. Copy the deployment URL.
6. In the app, open Settings and enter the Web App URL and the same access token.

The API reads the existing sheets and their first-row headers. It does not replace or rename the current workbook tabs.

## Sheet mapping
- Census: `Ward_Census_Master`
- Patient task / investigation log: `Master_Log`
- To-do list: `Today_ToDo`
- Culture tracking: `Culture_Tracker`
- Pending reports: `Pending_Reports`

## X-ray archive (initial local-storage stage)

The X-ray archive is a separate tab in the Android app. It uses the synced patient register to associate each image with a patient (IP number, with patient name as a fallback). Images are copied into the app's private internal storage under `files/xray_archive/`; metadata is kept in a local JSON index. Images can be added, searched, previewed and deleted while offline. The initial version does not upload X-rays to Google Drive or sync them between phones. Images and the index are removed if the app is uninstalled or its app data is cleared; implement a controlled encrypted backup/export before relying on this as the sole archive.

The archive follows the X-ray repository's clinical workflow (patient-linked serial studies, date, AP/PA/Lateral view and notes), while using local Android storage first. Android's system document picker is used for user-selected images, avoiding broad storage permissions.

## Important
This first Android implementation is a read-focused companion. It does not yet write clinical records, mark results complete, create admissions, generate PDF/Excel exports, or send WhatsApp messages from the app. Those write/report flows should be added after validating the workbook headers and deployment access. Do not put real patient data into a public test deployment. Use a restricted deployment and secure token handling; a token embedded in a distributed APK can be extracted, so production use should move authentication to per-user identity / a protected backend.
