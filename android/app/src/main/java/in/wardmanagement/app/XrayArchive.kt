package com.wardmanagement.app

import android.content.Context
import android.content.ClipData
import android.util.AtomicFile
import android.net.Uri
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import androidx.core.content.FileProvider
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private data class LocalXray(
    val id: String,
    val patientKey: String,
    val patientName: String,
    val ipNumber: String,
    val patientAge: String,
    val patientSex: String,
    val dateTaken: String,
    val view: String,
    val notes: String,
    val filePath: String,
    val filename: String,
    val mediaType: String = "image",
    val savedAt: Long
)

private class LocalXrayStore(private val context: Context) {
    private val folder = File(context.filesDir, "xray_archive").apply { mkdirs() }
    private val index = File(folder, "index.json")
    private val atomicIndex = AtomicFile(index)

    // Never trust a path restored from an old/corrupted local index. Archive media
    // operations are restricted to files directly inside this app-private folder.
    private fun managedFile(path: String): File? = try {
        if (path.isBlank()) null else {
            val root = folder.canonicalFile
            val candidate = File(path).canonicalFile
            candidate.takeIf { it.parentFile == root }
        }
    } catch (_: Exception) { null }

    fun all(): List<LocalXray> {
        val hasBase = index.exists()
        val hasBackup = File(index.path + ".bak").exists()
        if (!hasBase && !hasBackup) return emptyList()
        return try {
            val array = atomicIndex.openRead().bufferedReader(Charsets.UTF_8).use { JSONArray(it.readText()) }
            val seenIds = mutableSetOf<String>()
            (0 until array.length()).map { i ->
                val o = array.optJSONObject(i)
                    ?: throw IllegalStateException("Archive index contains an invalid record at position $i.")
                val id = o.optString("id")
                require(id.isNotBlank()) { "Archive record $i has no ID." }
                require(seenIds.add(id)) { "Archive index contains duplicate record ID '$id'." }
                LocalXray(
                    id = id,
                    patientKey = o.optString("patientKey"),
                    patientName = o.optString("patientName"),
                    ipNumber = o.optString("ipNumber"),
                    patientAge = o.optString("patientAge"),
                    patientSex = o.optString("patientSex"),
                    dateTaken = o.optString("dateTaken"),
                    view = o.optString("view"),
                    notes = o.optString("notes"),
                    filePath = managedFile(o.optString("filePath"))?.absolutePath.orEmpty(),
                    filename = o.optString("filename"),
                    mediaType = o.optString("mediaType", "image"),
                    savedAt = o.optLong("savedAt")
                )
            }
        } catch (e: Exception) {
            throw IllegalStateException(
                "The X-ray archive index could not be read. The original file has been preserved. Restore a ZIP or metadata backup.",
                e
            )
        }
    }

    fun add(uri: Uri, patientKey: String, patientName: String, ip: String, age: String, sex: String, date: String, view: String, notes: String, mediaType: String = "image"): LocalXray {
        val id = UUID.randomUUID().toString()
        val mime = context.contentResolver.getType(uri) ?: if (mediaType == "video") "video/mp4" else "image/jpeg"
        val ext = when {
            mime.contains("png") -> "png"
            mime.contains("webp") -> "webp"
            mime.contains("heic") -> "heic"
            mime.contains("mp4") -> "mp4"
            mime.contains("3gpp") -> "3gp"
            mime.contains("quicktime") -> "mov"
            mime.contains("webm") -> "webm"
            else -> if (mediaType == "video") "mp4" else "jpg"
        }
        val file = File(folder, "$id.$ext")
        try {
            context.contentResolver.openInputStream(uri).use { input ->
                requireNotNull(input) { "Unable to read selected image" }.use { source ->
                    file.outputStream().use { target -> source.copyTo(target) }
                }
            }
            require(file.exists() && file.length() > 0L) { "The selected image could not be copied to app storage" }
        } catch (e: Exception) {
            file.delete()
            throw e
        }
        val item = LocalXray(id, patientKey, patientName, ip, age, sex, date, view, notes, file.absolutePath, file.name, mediaType, System.currentTimeMillis())
        try {
            write(all().plus(item))
        } catch (e: Exception) {
            // A failed index commit must not leave an unreferenced media file behind.
            file.delete()
            throw e
        }
        return item
    }

    fun deleteLocalCopy(id: String) {
        val current = all()
        val target = current.firstOrNull { it.id == id } ?: return
        val updated = current.map { item ->
            if (item.id == id) item.copy(filePath = "") else item
        }
        // Persist metadata first. If the index write fails, keep the original media file.
        write(updated)
        managedFile(target.filePath)?.delete()
    }

    fun delete(id: String) {
        val current = all()
        val target = current.firstOrNull { it.id == id } ?: return
        val remaining = current.filterNot { it.id == id }
        // Commit the index before deleting media so a failed write cannot orphan a record.
        write(remaining)
        TelegramUploadRegistry.remove(context, id)
        managedFile(target.filePath)?.delete()
    }

    fun cleanupUploadedLocalCopies(): Pair<Int, Long> {
        val current = all()
        val candidates = current.mapNotNull { item ->
            val file = managedFile(item.filePath)
            val telegramId = TelegramUploadRegistry.get(context, item.id, item.filename)
            if (file != null && file.isFile && file.length() > 0L && telegramId.isNotBlank()) item to file else null
        }
        if (candidates.isEmpty()) return 0 to 0L

        // Commit the index before unlinking media. If the atomic index write fails,
        // every original file is still intact and referenced by the old index.
        val candidateIds = candidates.map { it.first.id }.toSet()
        write(current.map { if (it.id in candidateIds) it.copy(filePath = "") else it })

        var deletedCount = 0
        var freedBytes = 0L
        val undeletedPaths = mutableMapOf<String, String>()
        candidates.forEach { (item, file) ->
            val size = file.length()
            if (file.delete()) {
                deletedCount++
                freedBytes += size
            } else {
                undeletedPaths[item.id] = file.absolutePath
            }
        }
        // A failed unlink must not make a still-present local file disappear from the UI.
        if (undeletedPaths.isNotEmpty()) {
            write(all().map { item ->
                undeletedPaths[item.id]?.let { item.copy(filePath = it) } ?: item
            })
        }
        return deletedCount to freedBytes
    }

    fun exportMetadata(output: OutputStream) {
        val root = JSONObject().apply {
            put("format", "ward-manager-xray-metadata")
            put("schemaVersion", 1)
            put("exportedAt", System.currentTimeMillis())
            put("records", JSONArray().apply {
                all().forEach { item ->
                    val localExists = item.filePath.isNotBlank() && File(item.filePath).isFile && File(item.filePath).length() > 0L
                    put(JSONObject().apply {
                        put("id", item.id); put("patientKey", item.patientKey)
                        put("patientName", item.patientName); put("ipNumber", item.ipNumber)
                        put("patientAge", item.patientAge); put("patientSex", item.patientSex)
                        put("dateTaken", item.dateTaken); put("view", item.view); put("notes", item.notes)
                        put("filename", item.filename); put("mediaType", item.mediaType); put("savedAt", item.savedAt)
                        put("localAvailable", localExists)
                        put("telegramFileId", TelegramUploadRegistry.get(context, item.id, item.filename))
                    })
                }
            })
        }
        output.bufferedWriter(Charsets.UTF_8).use { it.write(root.toString(2)) }
    }

    fun importMetadata(input: InputStream): Int {
        val bytes = ByteArrayOutputStream()
        copyZipEntryBounded(input, bytes, MAX_BACKUP_MANIFEST_BYTES)
        val root = JSONObject(bytes.toString(Charsets.UTF_8.name()))
        require(root.optString("format") == "ward-manager-xray-metadata") {
            "This is not a Ward Manager metadata export."
        }
        val array = root.optJSONArray("records") ?: throw IllegalArgumentException("Metadata file has no records.")
        // An explicit import may also be the recovery route for a damaged index.
        val merged = runCatching { all() }.getOrDefault(emptyList()).associateBy { it.id }.toMutableMap()
        val pendingRemoteRefs = mutableListOf<Triple<String, String, String>>()
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            val id = o.optString("id").ifBlank { UUID.randomUUID().toString() }
            val existing = merged[id]
            val localPath = existing?.filePath?.let { managedFile(it) }
                ?.takeIf { it.isFile && it.length() > 0L }?.absolutePath.orEmpty()
            val item = LocalXray(
                id = id, patientKey = o.optString("patientKey"), patientName = o.optString("patientName"),
                ipNumber = o.optString("ipNumber"), patientAge = o.optString("patientAge"),
                patientSex = o.optString("patientSex"), dateTaken = o.optString("dateTaken"),
                view = o.optString("view"), notes = o.optString("notes"),
                filePath = localPath, filename = o.optString("filename"),
                mediaType = o.optString("mediaType", "image"), savedAt = o.optLong("savedAt")
            )
            merged[id] = item
            val telegramId = o.optString("telegramFileId")
            if (telegramId.isNotBlank() && item.filename.isNotBlank() &&
                TelegramUploadRegistry.get(context, id, item.filename).isBlank()) {
                pendingRemoteRefs += Triple(id, item.filename, telegramId)
            }
        }
        write(merged.values.toList())
        pendingRemoteRefs.forEach { (id, filename, telegramId) ->
            TelegramUploadRegistry.put(context, id, filename, telegramId)
        }
        return array.length()
    }

    fun exportCsv(output: OutputStream) {
        fun cell(value: String): String {
            val firstMeaningful = value.dropWhile { it.isWhitespace() }.firstOrNull()
            val safe = if (firstMeaningful in setOf('=', '+', '@', '\t', '\r')) "'$value" else value
            return "\"" + safe.replace("\"", "\"\"") + "\""
        }
        output.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write("record_id,patient_name,age,sex,ip_number,date,view,notes,media_type,filename,local_available,telegram_uploaded,telegram_file_id,saved_at")
            writer.newLine()
            all().forEach { item ->
                val local = item.filePath.isNotBlank() && File(item.filePath).isFile && File(item.filePath).length() > 0L
                val telegramId = TelegramUploadRegistry.get(context, item.id, item.filename)
                val values = listOf(item.id,item.patientName,item.patientAge,item.patientSex,item.ipNumber,item.dateTaken,item.view,item.notes,item.mediaType,item.filename,local.toString(),telegramId.isNotBlank().toString(),telegramId,item.savedAt.toString())
                writer.write(values.joinToString(",") { cell(it) })
                writer.newLine()
            }
        }
    }

    fun exportBackup(output: OutputStream, selected: List<LocalXray> = all()) {
        ZipOutputStream(output.buffered()).use { zip ->
            val manifest = JSONArray()
            val usedEntryNames = mutableSetOf<String>()
            selected.forEach { item ->
                val file = managedFile(item.filePath)
                val localAvailable = file?.isFile == true && file.length() > 0L
                val safeId = item.id.replace(Regex("[^A-Za-z0-9._-]"), "_").replace("..", "_").take(128).ifBlank { "record" }
                val archiveBase = "files/$safeId.${file?.extension.orEmpty()}"
                var entryName = if (localAvailable) archiveBase else ""
                var suffix = 2
                while (entryName.isNotBlank() && !usedEntryNames.add(entryName)) {
                    val extension = file?.extension.orEmpty()
                    val stem = archiveBase.removeSuffix(".$extension")
                    entryName = if (extension.isBlank()) "${stem}_$suffix" else "${stem}_$suffix.$extension"
                    suffix++
                }
                if (localAvailable && file != null) {
                    zip.putNextEntry(ZipEntry(entryName))
                    file.inputStream().buffered().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
                manifest.put(JSONObject().apply {
                    put("id", item.id); put("patientKey", item.patientKey)
                    put("patientName", item.patientName); put("ipNumber", item.ipNumber)
                    put("patientAge", item.patientAge); put("patientSex", item.patientSex)
                    put("telegramFileId", TelegramUploadRegistry.get(context, item.id, item.filename))
                    put("dateTaken", item.dateTaken); put("view", item.view)
                    put("notes", item.notes); put("filename", item.filename)
                    put("mediaType", item.mediaType); put("savedAt", item.savedAt)
                    put("localAvailable", localAvailable)
                    put("archiveEntry", entryName)
                })
            }
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest.toString(2).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
    }

    private fun copyZipEntryBounded(input: InputStream, output: OutputStream, maxBytes: Long): Long {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= maxBytes) { "Backup contains an oversized file." }
            output.write(buffer, 0, count)
        }
        return total
    }

    fun restoreBackup(input: InputStream): Int {
        val folder = File(context.filesDir, "xray_archive").apply { mkdirs() }
        val entries = mutableMapOf<String, File>()
        val createdFiles = mutableListOf<File>()
        var manifestText: String? = null
        var totalMediaBytes = 0L
        var entryCount = 0
        var indexCommitted = false

        try {
            ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entryCount++
                    require(entryCount <= MAX_BACKUP_ENTRIES) { "Backup contains too many ZIP entries." }
                    if (entry.isDirectory) {
                        require(entry.name == "files/") { "Backup contains an unexpected directory." }
                    } else if (entry.name == "manifest.json") {
                        require(manifestText == null) { "Backup contains more than one manifest." }
                        val bytes = ByteArrayOutputStream()
                        copyZipEntryBounded(zip, bytes, MAX_BACKUP_MANIFEST_BYTES)
                        manifestText = bytes.toString(Charsets.UTF_8.name())
                    } else {
                        require(entry.name.startsWith("files/") &&
                            entry.name.length > 6 &&
                            entry.name.substring(6).matches(Regex("[A-Za-z0-9._-]+")) &&
                            !entry.name.substring(6).contains("..")) {
                            "Backup contains an unsafe or unsupported file path."
                        }
                        require(!entries.containsKey(entry.name)) { "Backup contains duplicate media entries." }
                        val destination = File(folder, "restore_${UUID.randomUUID()}_${entry.name.substringAfterLast('/')}")
                        val size = destination.outputStream().buffered().use {
                            copyZipEntryBounded(zip, it, MAX_BACKUP_FILE_BYTES)
                        }
                        require(size > 0L) { "Backup contains an empty media file." }
                        totalMediaBytes += size
                        require(totalMediaBytes <= MAX_BACKUP_TOTAL_BYTES) { "Backup media exceeds the safe restore size limit." }
                        entries[entry.name] = destination
                        createdFiles += destination
                    }
                    zip.closeEntry()
                }
            }

            val text = manifestText ?: throw IllegalArgumentException("Backup manifest is missing.")
            val array = JSONArray(text)
            require(array.length() <= MAX_BACKUP_RECORDS) { "Backup contains too many archive records." }
            // A ZIP restore is an explicit recovery action, so start from an empty
            // index when the old index is unreadable rather than blocking recovery.
            val merged = runCatching { all() }.getOrDefault(emptyList()).associateBy { it.id }.toMutableMap()
            val pendingRemoteRefs = mutableListOf<Triple<String, String, String>>()
            val retainedFiles = mutableSetOf<File>()
            var processed = 0

            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                val id = o.optString("id").ifBlank { UUID.randomUUID().toString() }
                val archivedPath = o.optString("archiveEntry")
                val restoredFile = if (archivedPath.isBlank()) null else
                    entries[archivedPath] ?: throw IllegalArgumentException("Backup media is missing for archive record $id.")
                val existing = merged[id]
                val existingLocalFile = existing?.filePath?.let { managedFile(it) }
                    ?.takeIf { it.isFile && it.length() > 0L }
                val chosenFile = existingLocalFile ?: restoredFile
                val item = if (existing != null) {
                    // Repeated restores are idempotent: keep the current record and its
                    // local media; only fill a missing local copy from the backup.
                    if (existingLocalFile == null && restoredFile != null) {
                        existing.copy(filePath = restoredFile.absolutePath)
                    } else existing
                } else {
                    LocalXray(
                        id = id, patientKey = o.optString("patientKey"),
                        patientName = o.optString("patientName"), ipNumber = o.optString("ipNumber"),
                        patientAge = o.optString("patientAge"), patientSex = o.optString("patientSex"),
                        dateTaken = o.optString("dateTaken"), view = o.optString("view"),
                        notes = o.optString("notes"), filePath = chosenFile?.absolutePath.orEmpty(),
                        filename = o.optString("filename", restoredFile?.name.orEmpty()),
                        mediaType = o.optString("mediaType", "image"), savedAt = o.optLong("savedAt")
                    )
                }
                merged[id] = item
                if (chosenFile != null && restoredFile == chosenFile) retainedFiles += restoredFile
                val telegramId = o.optString("telegramFileId")
                val filename = o.optString("filename", item.filename)
                if (telegramId.isNotBlank() && TelegramUploadRegistry.get(context, id, item.filename).isBlank()) {
                    pendingRemoteRefs += Triple(id, filename, telegramId)
                }
                processed++
            }

            // The index is committed before preferences are updated or temporary copies removed.
            write(merged.values.toList())
            indexCommitted = true
            pendingRemoteRefs.forEach { (id, filename, telegramId) ->
                TelegramUploadRegistry.put(context, id, filename, telegramId)
            }
            createdFiles.filterNot { it in retainedFiles }.forEach { it.delete() }
            return processed
        } catch (e: Exception) {
            // Once the index is committed, retained files are live data and must
            // never be removed by rollback of a later preferences/cleanup failure.
            if (!indexCommitted) createdFiles.forEach { it.delete() }
            throw e
        }
    }

    private companion object {
        const val MAX_BACKUP_ENTRIES = 5000
        const val MAX_BACKUP_RECORDS = 20000
        const val MAX_BACKUP_MANIFEST_BYTES = 32L * 1024L * 1024L
        const val MAX_BACKUP_FILE_BYTES = 2L * 1024L * 1024L * 1024L
        const val MAX_BACKUP_TOTAL_BYTES = 4L * 1024L * 1024L * 1024L
    }

    private fun write(items: List<LocalXray>) {
        val array = JSONArray()
        items.forEach { x ->
            array.put(JSONObject().apply {
                put("id", x.id); put("patientKey", x.patientKey); put("patientName", x.patientName)
                put("ipNumber", x.ipNumber); put("patientAge", x.patientAge); put("patientSex", x.patientSex); put("dateTaken", x.dateTaken); put("view", x.view)
                put("notes", x.notes); put("filePath", x.filePath); put("filename", x.filename)
                put("mediaType", x.mediaType); put("savedAt", x.savedAt)
            })
        }
        val stream = atomicIndex.startWrite()
        try {
            stream.write(array.toString().toByteArray(Charsets.UTF_8))
            atomicIndex.finishWrite(stream)
        } catch (e: Exception) {
            atomicIndex.failWrite(stream)
            throw e
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun XrayArchiveScreen(patientRows: List<Map<String, String>>) {
    val context = LocalContext.current
    val store = remember { LocalXrayStore(context) }
    val scope = rememberCoroutineScope()
    val initialArchiveLoad = remember { runCatching { store.all() } }
    var archiveLoadError by remember { mutableStateOf(initialArchiveLoad.exceptionOrNull()?.message) }
    var registryRevision by remember { mutableIntStateOf(0) }
    DisposableEffect(context) {
        val preferences = context.getSharedPreferences("telegram_uploaded_file_ids", Context.MODE_PRIVATE)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            registryRevision++
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var records by remember { mutableStateOf(initialArchiveLoad.getOrElse { emptyList() }) }
    var selectedPatient by remember { mutableStateOf<Map<String, String>?>(null) }
    var addPatientPickerOpen by remember { mutableStateOf(false) }
    var addPatientPickerQuery by remember { mutableStateOf("") }
    var archivePatientPickerOpen by remember { mutableStateOf(false) }
    var archivePatientPickerQuery by remember { mutableStateOf("") }
    var archivePatientKey by remember { mutableStateOf<String?>(null) }
    var viewMenu by remember { mutableStateOf(false) }
    var view by remember { mutableStateOf("PA") }
    var date by remember { mutableStateOf(SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())) }
    var notes by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var mediaFilter by remember { mutableStateOf("All") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var remotePreviewError by remember { mutableStateOf<String?>(null) }
    var downloadingRecordId by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<LocalXray?>(null) }
    var confirmDelete by remember { mutableStateOf<LocalXray?>(null) }
    var confirmDeleteLocal by remember { mutableStateOf<LocalXray?>(null) }
    var confirmBulkCleanup by remember { mutableStateOf(false) }
    var exportSelection by remember { mutableStateOf<List<LocalXray>>(emptyList()) }
    var telegramStatus by remember { mutableStateOf(TelegramConfigStore.status(context)) }
    val telegramConfigPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    val jsonText = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                            ?: throw IllegalStateException("Unable to read Telegram configuration file")
                    }
                    withContext(Dispatchers.IO) { TelegramConfigStore.importConfig(context, jsonText) }
                    telegramStatus = TelegramConfigStore.status(context)
                    error = "Telegram configuration imported. Test with a non-patient file before enabling clinical uploads."
                } catch (e: Exception) {
                    error = e.message ?: "Telegram configuration import failed"
                } finally { busy = false }
            }
        }
    }
    val backupExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { store.exportBackup(it, exportSelection) }
                            ?: throw IllegalStateException("Unable to create backup file")
                    }
                    error = "Backup exported successfully."
                } catch (e: Exception) { error = e.message ?: "Backup export failed" }
                busy = false
            }
        }
    }
    val metadataExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { store.exportMetadata(it) }
                            ?: throw IllegalStateException("Unable to create metadata file")
                    }
                    error = "Metadata JSON exported. Keep it secure; it contains patient-identifiable information."
                } catch (e: Exception) { error = e.message ?: "Metadata export failed" }
                busy = false
            }
        }
    }
    val csvExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { store.exportCsv(it) }
                            ?: throw IllegalStateException("Unable to create CSV file")
                    }
                    error = "CSV metadata exported."
                } catch (e: Exception) { error = e.message ?: "CSV export failed" }
                busy = false
            }
        }
    }
    val metadataImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    val count = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { store.importMetadata(it) }
                            ?: throw IllegalStateException("Unable to read metadata file")
                    }
                    records = withContext(Dispatchers.IO) { store.all() }
                    archiveLoadError = null
                    error = "Metadata imported. $count record(s) processed."
                } catch (e: Exception) { error = e.message ?: "Metadata import failed" }
                busy = false
            }
        }
    }
    val backupImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    val count = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { store.restoreBackup(it) }
                            ?: throw IllegalStateException("Unable to read selected backup")
                    }
                    records = withContext(Dispatchers.IO) { store.all() }
                    archiveLoadError = null
                    error = "Backup restored. Archive now contains ${records.size} item(s)."
                } catch (e: Exception) { error = e.message ?: "Backup restore failed" }
                busy = false
            }
        }
    }

    fun field(p: Map<String, String>, vararg aliases: String): String {
        val wanted = aliases.map { it.lowercase().replace(Regex("[^a-z0-9]"), "") }.toSet()
        return p.entries.firstOrNull { (key, value) ->
            key.lowercase().replace(Regex("[^a-z0-9]"), "") in wanted && value.isNotBlank()
        }?.value.orEmpty()
    }
    fun patientName(p: Map<String, String>) = field(p, "Patient", "Patient Name", "Name", "Name of Patient", "Patient_Name").ifBlank { "Unnamed patient" }
    fun patientIp(p: Map<String, String>) = field(p, "IP_No", "IP No", "IP Number", "IP", "Inpatient Number")
    fun patientAge(p: Map<String, String>) = field(p, "Age", "Patient Age", "Age (Years)")
    fun patientSex(p: Map<String, String>) = field(p, "Sex", "Gender")
    fun patientKey(p: Map<String, String>) = patientIp(p).ifBlank { patientName(p) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val patient = selectedPatient
        if (uri != null && patient != null) {
            busy = true
            error = null
            scope.launch {
                try {
                    val saved = withContext(Dispatchers.IO) {
                        store.add(uri, patientKey(patient), patientName(patient), patientIp(patient), patientAge(patient), patientSex(patient), date, view, notes)
                    }
                    TelegramUploadQueue.enqueue(context, File(saved.filePath), saved.patientName, saved.patientAge, saved.patientSex, saved.ipNumber, saved.dateTaken, saved.view, saved.notes, saved.id)
                    records = withContext(Dispatchers.IO) { store.all() }
                    notes = ""
                    preview = saved
                } catch (e: Exception) { error = e.message ?: "Could not save image" }
                busy = false
            }
        }
    }

    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val patient = selectedPatient
        if (uri != null && patient != null) {
            busy = true
            error = null
            scope.launch {
                try {
                    val saved = withContext(Dispatchers.IO) {
                        store.add(uri, patientKey(patient), patientName(patient), patientIp(patient), patientAge(patient), patientSex(patient), date, "CT video", notes, "video")
                    }
                    TelegramUploadQueue.enqueue(context, File(saved.filePath), saved.patientName, saved.patientAge, saved.patientSex, saved.ipNumber, saved.dateTaken, saved.view, saved.notes, saved.id)
                    records = withContext(Dispatchers.IO) { store.all() }
                    notes = ""
                } catch (e: Exception) { error = e.message ?: "Could not save CT video" }
                busy = false
            }
        }
    }

    if (archiveLoadError != null) {
        AlertDialog(
            onDismissRequest = { },
            title = { Text("X-ray archive needs recovery") },
            text = {
                Text(
                    (archiveLoadError ?: "The archive could not be read.") +
                        "\n\nChoose a ZIP backup to restore images/videos, or a metadata JSON export to recover the archive index."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    backupImporter.launch(arrayOf("application/zip", "application/octet-stream"))
                }, enabled = !busy) { Text("Restore ZIP backup") }
            },
            dismissButton = {
                TextButton(onClick = {
                    metadataImporter.launch(arrayOf("application/json", "text/json", "text/plain"))
                }, enabled = !busy) { Text("Import metadata JSON") }
            }
        )
    }

    val patientOptions = patientRows.distinctBy { patientKey(it) }.sortedBy { patientName(it) }
    val registryVersion = registryRevision
    val localRecords = remember(records) { records.filter { it.filePath.isNotBlank() && File(it.filePath).isFile && File(it.filePath).length() > 0L } }
    val telegramBackedRecords = remember(records, registryVersion) {
        records.filter { TelegramUploadRegistry.get(context, it.id, it.filename).isNotBlank() }
    }
    val pendingBackupRecords = remember(localRecords, registryVersion) {
        localRecords.filter { TelegramUploadRegistry.get(context, it.id, it.filename).isBlank() }
    }
    val localStorageBytes = remember(localRecords) { localRecords.sumOf { File(it.filePath).length() } }
    val cxrCount = records.count { it.mediaType != "video" }
    val ctCount = records.count { it.mediaType == "video" }
    val cleanupCount = remember(localRecords, registryVersion) {
        localRecords.count { TelegramUploadRegistry.get(context, it.id, it.filename).isNotBlank() }
    }
    val cleanupBytes = remember(localRecords, registryVersion) {
        localRecords.filter { TelegramUploadRegistry.get(context, it.id, it.filename).isNotBlank() }
            .sumOf { File(it.filePath).length() }
    }

    val filtered = records.filter { record ->
        (archivePatientKey == null || record.patientKey == archivePatientKey) &&
            (query.isBlank() || "${record.patientName} ${record.ipNumber}".contains(query, true)) &&
            (mediaFilter == "All" || (mediaFilter == "CXR" && record.mediaType != "video") ||
                (mediaFilter == "CT video" && record.mediaType == "video"))
    }.sortedWith(compareByDescending<LocalXray> { it.dateTaken }.thenByDescending { it.savedAt })

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 20.dp)
    ) {
        item {
            Column {
                Text("X-ray archive", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Color(0xFF12304A))
                Text("Serial chest X-rays linked to each patient", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFF4F8FB)), shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Cloud, contentDescription = null, tint = Color(0xFF246B8E))
                        Spacer(Modifier.width(8.dp))
                        Text("CXR storage management", fontWeight = FontWeight.Bold, color = Color(0xFF12304A))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column {
                            Text(formatStorageSize(localStorageBytes), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text("Used on this device", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text("${records.size}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text("Total archive records", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                        }
                    }
                    Divider()
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("CXR images", color = Color.Gray)
                        Text("$cxrCount", fontWeight = FontWeight.SemiBold)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("CT videos", color = Color.Gray)
                        Text("$ctCount", fontWeight = FontWeight.SemiBold)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Telegram upload recorded", color = Color.Gray)
                        Text("${telegramBackedRecords.size}", fontWeight = FontWeight.SemiBold, color = Color(0xFF087E8B))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Awaiting Telegram backup", color = Color.Gray)
                        Text("${pendingBackupRecords.size}", fontWeight = FontWeight.SemiBold, color = if (pendingBackupRecords.isEmpty()) Color(0xFF087E8B) else Color(0xFFB45309))
                    }
                    OutlinedButton(
                        onClick = { confirmBulkCleanup = true },
                        enabled = !busy && cleanupCount > 0,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Free ${formatStorageSize(cleanupBytes)} from uploaded files ($cleanupCount)") }
                    Text("Bulk cleanup only removes local media for records with a saved Telegram file ID. Patient metadata and archive entries are retained. Files awaiting backup are never included.", color = Color.Gray, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Add imaging", fontWeight = FontWeight.Bold)
                    OutlinedButton(
                        onClick = { addPatientPickerQuery = ""; addPatientPickerOpen = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            selectedPatient?.let { "${patientName(it)} • ${patientIp(it)}" } ?: "Select patient",
                            modifier = Modifier.weight(1f),
                            maxLines = 1
                        )
                        Text("⌄")
                    }
                    OutlinedTextField(date, { date = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Date (YYYY-MM-DD)") }, singleLine = true)
                    Box {
                        OutlinedButton(onClick = { viewMenu = true }, modifier = Modifier.fillMaxWidth()) { Text("View: $view") }
                        DropdownMenu(expanded = viewMenu, onDismissRequest = { viewMenu = false }) {
                            listOf("PA", "AP", "Lateral").forEach { v -> DropdownMenuItem(text = { Text(v) }, onClick = { view = v; viewMenu = false }) }
                        }
                    }
                    OutlinedTextField(notes, { notes = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Clinical notes (optional)") }, minLines = 2)
                    Button(
                        onClick = { if (selectedPatient == null) error = "Select a patient first" else if (!date.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) error = "Enter date as YYYY-MM-DD" else picker.launch("image/*") },
                        enabled = !busy && patientOptions.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.AddPhotoAlternate, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (busy) "Saving image…" else "Choose X-ray image")
                    }
                    OutlinedButton(
                        onClick = {
                            if (selectedPatient == null) error = "Select a patient first"
                            else if (!date.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) error = "Enter date as YYYY-MM-DD"
                            else videoPicker.launch("video/*")
                        },
                        enabled = !busy && patientOptions.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.VideoLibrary, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Choose CT video")
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { metadataExporter.launch("WardManager_Xray_Metadata.json") },
                            enabled = !busy && records.isNotEmpty(),
                            modifier = Modifier.weight(1f)
                        ) { Text("Export metadata JSON") }
                        OutlinedButton(
                            onClick = { csvExporter.launch("WardManager_Xray_Metadata.csv") },
                            enabled = !busy && records.isNotEmpty(),
                            modifier = Modifier.weight(1f)
                        ) { Text("Export CSV") }
                    }
                    OutlinedButton(
                        onClick = { metadataImporter.launch(arrayOf("application/json", "text/json", "text/plain")) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Import metadata JSON") }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { exportSelection = records; backupExporter.launch("WardManager_Xray_CT_Backup.zip") },
                            enabled = !busy && records.isNotEmpty(),
                            modifier = Modifier.weight(1f)
                        ) { Text("Export backup") }
                        OutlinedButton(
                            onClick = { backupImporter.launch(arrayOf("application/zip", "application/octet-stream")) },
                            enabled = !busy,
                            modifier = Modifier.weight(1f)
                        ) { Text("Restore backup") }
                    }
                    Text("Metadata exports include every archive record, including Telegram-only items, but no images or videos. ZIP backup includes media when locally available. Keep exports secure because they contain identifiable patient information.", color = Color.Gray, style = MaterialTheme.typography.labelSmall)
                    Divider()
                    Text("Telegram automatic backup", fontWeight = FontWeight.Bold)
                    Text(telegramStatus, color = if (telegramStatus.contains("ON")) Color(0xFF087E8B) else Color.Gray, style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(
                        onClick = { telegramConfigPicker.launch(arrayOf("application/json", "text/json", "text/plain")) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Import Telegram config JSON") }
                    Text("Uploads are queued on this phone when imaging is saved and a network is available. Patient identifiers and notes are excluded from Telegram captions by default; you can explicitly enable them in Settings. The image itself and its filename may still identify the patient.", color = Color.Gray, style = MaterialTheme.typography.labelSmall)
                    if (patientOptions.isEmpty()) Text("No patient records were detected in the imported workbook. Import the worksheet containing patient names and IP numbers.", color = Color(0xFFB45309), style = MaterialTheme.typography.bodySmall)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Retrieve previous X-rays", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Color(0xFF12304A))
                Box {
                    OutlinedButton(onClick = { archivePatientPickerQuery = ""; archivePatientPickerOpen = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            archivePatientKey?.let { key ->
                                records.firstOrNull { it.patientKey == key }?.let { "${it.patientName} • ${it.ipNumber}" } ?: "Selected patient"
                            } ?: "All patients",
                            modifier = Modifier.weight(1f),
                            maxLines = 1
                        )
                    }

                }
                OutlinedTextField(
                    query,
                    { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Search by patient name / IP number") },
                    singleLine = true
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("All", "CXR", "CT video").forEach { filter ->
                        FilterChip(
                            selected = mediaFilter == filter,
                            onClick = { mediaFilter = filter },
                            label = { Text(filter) }
                        )
                    }
                }
                Text("${filtered.size} matching record(s)", color = Color.Gray, style = MaterialTheme.typography.labelMedium)
                if (archivePatientKey != null) {
                    val patientRecords = filtered
                    val patientLabel = patientRecords.firstOrNull()?.patientName?.replace(Regex("[^A-Za-z0-9_-]"), "_") ?: "Patient"
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { exportSelection = patientRecords.filter { it.mediaType != "video" }; backupExporter.launch(patientLabel + "_Xray.zip") }, enabled = !busy && patientRecords.any { it.mediaType != "video" }, modifier = Modifier.weight(1f)) { Text("Export patient X-rays") }
                        OutlinedButton(onClick = { exportSelection = patientRecords.filter { it.mediaType == "video" }; backupExporter.launch(patientLabel + "_CT.zip") }, enabled = !busy && patientRecords.any { it.mediaType == "video" }, modifier = Modifier.weight(1f)) { Text("Export patient CT") }
                    }
                }
            }
        }
        items(filtered, key = { it.id }) { x ->
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    val localAvailable = x.filePath.isNotBlank() && File(x.filePath).isFile && File(x.filePath).length() > 0L
                    if (!localAvailable) {
                        Box(
                            Modifier.fillMaxWidth().height(150.dp).background(Color(0xFFEAF1F6), RoundedCornerShape(12.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Default.Cloud, null, tint = Color(0xFF246B8E), modifier = Modifier.size(38.dp))
                                Text("Local copy not stored on this device", fontWeight = FontWeight.SemiBold, color = Color(0xFF12304A))
                                Text("Metadata retained in archive", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                            }
                        }
                    } else if (x.mediaType == "video") {
                        Box(
                            Modifier.fillMaxWidth().height(190.dp).background(Color(0xFF102A40), RoundedCornerShape(12.dp))
                                .clickable { openVideoExternally(context, x) { error = it } },
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Default.PlayArrow, null, tint = Color.White, modifier = Modifier.size(54.dp))
                                Text("CT VIDEO • Tap to play", color = Color.White, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    } else {
                        AsyncImage(
                            model = File(x.filePath),
                            contentDescription = "Chest X-ray for ${x.patientName}",
                            modifier = Modifier.fillMaxWidth().height(190.dp).clickable { preview = x },
                            contentScale = ContentScale.Fit,
                            onError = { error = "The X-ray was saved, but this image format could not be previewed. Try a JPG or PNG copy." }
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(x.patientName, fontWeight = FontWeight.Bold, color = Color(0xFF12304A))
                            Text(
                                "${x.patientAge.ifBlank { "Age not recorded" }} • ${x.patientSex.ifBlank { "Sex not recorded" }}",
                                color = Color(0xFF40596B),
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text("IP: ${x.ipNumber.ifBlank { "Not recorded" }}", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
                        }
                        AssistChip(onClick = { if (x.mediaType == "video") openVideoExternally(context, x) { error = it } else preview = x }, label = { Text(if (x.mediaType == "video") "CT video" else x.view) })
                    }
                    Text("${x.dateTaken} • ${x.filename}", color = Color.Gray, style = MaterialTheme.typography.labelSmall)
                    if (x.notes.isNotBlank()) Text(x.notes, modifier = Modifier.padding(top = 5.dp))
                    val telegramFileId = remember(x.id, x.filename, registryVersion) { TelegramUploadRegistry.get(context, x.id, x.filename) }
                    val uploadStatus = remember(x.id, registryVersion) { TelegramUploadRegistry.status(context, x.id) }
                    if (telegramFileId.isBlank() && localAvailable) {
                        Text(
                            "Telegram backup: $uploadStatus",
                            color = when (uploadStatus) {
                                "Uploaded" -> Color(0xFF087E8B)
                                "Failed", "Local file missing", "Needs Telethon/Pyrogram", "Not configured" -> Color(0xFFB45309)
                                else -> Color.Gray
                            },
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (localAvailable) {
                                TextButton(
                                    onClick = {
                                        if (x.mediaType == "video") openVideoExternally(context, x) { remotePreviewError = it }
                                        else preview = x
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(if (x.mediaType == "video") "Play video" else "View full image", maxLines = 1)
                                }
                            }
                            if (telegramFileId.isNotBlank()) {
                                TextButton(
                                    onClick = {
                                        if (busy) return@TextButton
                                        busy = true
                                        error = null
                                        remotePreviewError = null
                                        downloadingRecordId = x.id
                                        scope.launch {
                                            try {
                                                val downloaded = withContext(Dispatchers.IO) {
                                                    TelegramRemoteFile.download(context, telegramFileId, x.filename)
                                                }
                                                require(downloaded.isFile && downloaded.length() > 0L) {
                                                    "Telegram returned an empty or unavailable file."
                                                }
                                                val remoteCopy = x.copy(filePath = downloaded.absolutePath)
                                                if (x.mediaType == "video") {
                                                    openVideoExternally(context, remoteCopy) { remotePreviewError = it }
                                                } else {
                                                    preview = remoteCopy
                                                }
                                            } catch (e: Exception) {
                                                remotePreviewError = "Could not open Telegram media. ${e.message ?: "Unknown download error"}"
                                            } finally {
                                                busy = false
                                                downloadingRecordId = null
                                            }
                                        }
                                    },
                                    enabled = !busy,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    if (downloadingRecordId == x.id) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                        Spacer(Modifier.width(6.dp))
                                        Text("Downloading", maxLines = 1)
                                    } else {
                                        Text("View Telegram file", maxLines = 1)
                                    }
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (telegramFileId.isNotBlank() && localAvailable) {
                                TextButton(
                                    onClick = { confirmDeleteLocal = x },
                                    enabled = !busy,
                                    modifier = Modifier.weight(1f)
                                ) { Text("Delete local copy", maxLines = 1) }
                            } else if (telegramFileId.isBlank() && localAvailable) {
                                TextButton(
                                    onClick = {
                                        if (!TelegramConfigStore.isAutoUploadReady(context)) {
                                            remotePreviewError = "Configure Telegram backup and enable automatic uploads before retrying."
                                        } else {
                                            TelegramUploadQueue.enqueue(
                                                context, File(x.filePath), x.patientName, x.patientAge, x.patientSex,
                                                x.ipNumber, x.dateTaken, x.view, x.notes, x.id
                                            )
                                            remotePreviewError = "Backup upload queued. Keep the local file until the archive shows it as uploaded."
                                        }
                                    },
                                    enabled = !busy && uploadStatus !in setOf("Queued", "Uploading", "Retrying"),
                                    modifier = Modifier.weight(1f)
                                ) { Text("Retry backup", maxLines = 1) }
                            }
                            TextButton(
                                onClick = { confirmDelete = x },
                                enabled = !busy,
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                            ) {
                                Icon(Icons.Default.Delete, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Delete", maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
        if (filtered.isEmpty()) item {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.Image, null, tint = Color.Gray, modifier = Modifier.size(40.dp))
                Text(
                    if (records.isEmpty()) "No X-rays have been saved yet."
                    else "No X-rays found for this patient/search. Select All patients to browse the archive.",
                    color = Color.Gray
                )
            }
        }
    }

    if (addPatientPickerOpen) {
        val matchingPatients = patientOptions.filter { patient ->
            "${patientName(patient)} ${patientIp(patient)}".contains(addPatientPickerQuery, ignoreCase = true)
        }
        AlertDialog(
            onDismissRequest = { addPatientPickerOpen = false },
            title = { Text("Select patient") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = addPatientPickerQuery,
                        onValueChange = { addPatientPickerQuery = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Search patient name or IP number") }
                    )
                    Column(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        matchingPatients.forEach { patient ->
                            TextButton(
                                onClick = {
                                    selectedPatient = patient
                                    addPatientPickerOpen = false
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    Text(patientName(patient), fontWeight = FontWeight.SemiBold)
                                    Text("IP: ${patientIp(patient).ifBlank { "Not recorded" }}", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                                }
                            }
                        }
                        if (matchingPatients.isEmpty()) Text("No matching patients found in the imported workbook.", color = Color.Gray)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { addPatientPickerOpen = false }) { Text("Close") } }
        )
    }

    if (archivePatientPickerOpen) {
        val archivePatients = records.distinctBy { it.patientKey }
            .filter { "${it.patientName} ${it.ipNumber}".contains(archivePatientPickerQuery, ignoreCase = true) }
            .sortedBy { it.patientName }
        AlertDialog(
            onDismissRequest = { archivePatientPickerOpen = false },
            title = { Text("Choose patient") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = archivePatientPickerQuery,
                        onValueChange = { archivePatientPickerQuery = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Search name or IP number") }
                    )
                    Column(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        TextButton(
                            onClick = { archivePatientKey = null; query = ""; archivePatientPickerOpen = false },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("All patients", modifier = Modifier.fillMaxWidth()) }
                        archivePatients.forEach { patient ->
                            TextButton(
                                onClick = { archivePatientKey = patient.patientKey; query = ""; archivePatientPickerOpen = false },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    Text(patient.patientName, fontWeight = FontWeight.SemiBold)
                                    Text("IP: ${patient.ipNumber.ifBlank { "Not recorded" }}", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                                }
                            }
                        }
                        if (archivePatients.isEmpty()) Text("No matching patients in the X-ray archive.", color = Color.Gray)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { archivePatientPickerOpen = false }) { Text("Close") } }
        )
    }

    preview?.let { x ->
        ZoomableXrayDialog(
            xray = x,
            onDismiss = {
                val previewFile = File(x.filePath)
                val temporaryFolder = File(context.cacheDir, "telegram_downloads")
                if (previewFile.parentFile == temporaryFolder) previewFile.delete()
                preview = null
            },
            onImageError = { error = "Image preview failed. Try a JPG or PNG copy." }
        )
    }
    remotePreviewError?.let { message ->
        AlertDialog(
            onDismissRequest = { remotePreviewError = null },
            title = { Text("Telegram media") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { remotePreviewError = null }) { Text("OK") }
            }
        )
    }
    if (confirmBulkCleanup) {
        AlertDialog(
            onDismissRequest = { confirmBulkCleanup = false },
            title = { Text("Free device storage?") },
            text = { Text("This will delete $cleanupCount local image/video file(s), freeing approximately ${formatStorageSize(cleanupBytes)}. Only files with a saved Telegram file ID are included. Archive metadata and Telegram references will remain. Confirm that the files are visible in your Telegram channel before proceeding.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmBulkCleanup = false
                    busy = true
                    scope.launch {
                        try {
                            val result = withContext(Dispatchers.IO) { store.cleanupUploadedLocalCopies() }
                            records = withContext(Dispatchers.IO) { store.all() }
                            error = "Storage cleanup complete: ${result.first} file(s) removed; ${formatStorageSize(result.second)} freed."
                        } catch (e: Exception) {
                            error = e.message ?: "Storage cleanup failed"
                        } finally { busy = false }
                    }
                }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Delete uploaded local copies") }
            },
            dismissButton = { TextButton(onClick = { confirmBulkCleanup = false }) { Text("Cancel") } }
        )
    }
    confirmDeleteLocal?.let { x ->
        AlertDialog(
            onDismissRequest = { confirmDeleteLocal = null },
            title = { Text("Delete local copy?") },
            text = { Text("A Telegram file ID is saved for this item. This removes only the copy stored on this device. The Telegram channel copy and saved file ID remain. Confirm that the upload is visible before continuing.") },
            confirmButton = {
                TextButton(onClick = {
                    store.deleteLocalCopy(x.id)
                    records = store.all()
                    confirmDeleteLocal = null
                    error = "Local media deleted. Metadata and Telegram reference remain in the archive."
                }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Delete local copy") }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteLocal = null }) { Text("Cancel") } }
        )
    }
    confirmDelete?.let { x ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete this X-ray?") },
            text = { Text("This permanently removes the archive record for ${x.patientName} from this device. It does not delete the Telegram channel copy.") },
            confirmButton = { TextButton(onClick = { store.delete(x.id); records = store.all(); confirmDelete = null }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } }
        )
    }
}


private fun formatStorageSize(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.getDefault(), "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.getDefault(), "%.1f MB", mb)
    return String.format(Locale.getDefault(), "%.2f GB", mb / 1024.0)
}

@Composable
private fun ZoomableXrayDialog(
    xray: LocalXray,
    onDismiss: () -> Unit,
    onImageError: () -> Unit
) {
    var scale by remember(xray.id) { mutableFloatStateOf(1f) }
    var offsetX by remember(xray.id) { mutableFloatStateOf(0f) }
    var offsetY by remember(xray.id) { mutableFloatStateOf(0f) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(
            modifier = Modifier.fillMaxSize().background(Color.Black)
        ) {
            AsyncImage(
                model = File(xray.filePath),
                contentDescription = "Zoomable chest X-ray for ${xray.patientName}",
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(xray.id) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val nextScale = (scale * zoom).coerceIn(1f, 6f)
                            scale = nextScale
                            offsetX = if (nextScale == 1f) 0f else offsetX + pan.x
                            offsetY = if (nextScale == 1f) 0f else offsetY + pan.y
                        }
                    }
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offsetX
                        translationY = offsetY
                    },
                contentScale = ContentScale.Fit,
                onError = { onImageError() }
            )
            Column(
                modifier = Modifier.align(Alignment.TopStart).fillMaxWidth()
                    .background(Color(0x99000000)).padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(xray.patientName, color = Color.White, fontWeight = FontWeight.Bold)
                        Text("${xray.dateTaken} • ${xray.view} view • IP: ${xray.ipNumber}", color = Color.White, style = MaterialTheme.typography.labelSmall)
                    }
                    TextButton(onClick = onDismiss) { Text("Close", color = Color.White) }
                }
                Text("Pinch to zoom • Drag to pan • Double-finger gesture to zoom", color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
            }
            TextButton(
                onClick = { scale = 1f; offsetX = 0f; offsetY = 0f },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp)
            ) { Text("Reset zoom", color = Color.White) }
        }
    }
}


private fun openVideoExternally(context: Context, video: LocalXray, onError: (String) -> Unit) {
    try {
        val file = File(video.filePath)
        if (!file.exists() || file.length() == 0L) {
            onError("The saved CT video file is missing or empty.")
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val mimeType = when (file.extension.lowercase(Locale.ROOT)) {
            "mp4", "m4v" -> "video/mp4"
            "3gp", "3gpp" -> "video/3gpp"
            "mov" -> "video/quicktime"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "avi" -> "video/x-msvideo"
            else -> "video/*"
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newUri(context.contentResolver, "Ward Manager media", uri)
        }
        context.startActivity(Intent.createChooser(intent, "Play CT video with"))
    } catch (e: Exception) {
        onError("Could not open an external video player. Install VLC or another video player and try again. ${e.message.orEmpty()}")
    }
}
