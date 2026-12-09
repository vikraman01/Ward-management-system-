/**
 * Ward Manager Android read API.
 * Add this file to the spreadsheet's bound Apps Script project.
 * Configure Script Property WARD_APP_TOKEN before deployment.
 *
 * This endpoint deliberately supports read-only list requests initially.
 * Never expose this web app publicly with real patient data.
 */
function doPost(e) {
  try {
    const body = JSON.parse((e && e.postData && e.postData.contents) || "{}");
    const expected = PropertiesService.getScriptProperties().getProperty("WARD_APP_TOKEN");
    if (!expected || body.token !== expected) return androidJson_({ ok: false, error: "Unauthorized" });
    if (body.action !== "list") return androidJson_({ ok: false, error: "Unsupported action" });
    const allowed = ["Ward_Census_Master", "Master_Log", "Today_ToDo", "Culture_Tracker", "Pending_Reports", "Daily_Census", "Daily_Summary", "Discharged_Pending_Reports"];
    if (allowed.indexOf(body.sheet) === -1) return androidJson_({ ok: false, error: "Sheet not allowed" });
    const sheet = SpreadsheetApp.getActiveSpreadsheet().getSheetByName(body.sheet);
    if (!sheet) return androidJson_({ ok: false, error: "Sheet not found: " + body.sheet });
    const values = sheet.getDataRange().getDisplayValues();
    if (values.length < 2) return androidJson_({ ok: true, rows: [] });
    const headers = values[0].map(function(h) { return String(h).trim(); });
    const rows = values.slice(1).filter(function(row) { return row.some(function(v) { return v !== ""; }); }).map(function(row) {
      const item = {};
      headers.forEach(function(header, i) { if (header) item[header] = row[i] || ""; });
      return item;
    });
    return androidJson_({ ok: true, rows: rows });
  } catch (err) {
    return androidJson_({ ok: false, error: String(err && err.message || err) });
  }
}
function androidJson_(data) {
  return ContentService.createTextOutput(JSON.stringify(data)).setMimeType(ContentService.MimeType.JSON);
}
