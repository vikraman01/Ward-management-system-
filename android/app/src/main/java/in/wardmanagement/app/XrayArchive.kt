package com.wardmanagement.app

import android.content.Context
import android.net.Uri
import android.app.Activity
import android.graphics.Matrix
import android.graphics.RectF
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.TextureView
import android.content.pm.ActivityInfo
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
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private data class LocalXray(
    val id: String,
    val patientKey: String,
    val patientName: String,
    val ipNumber: String,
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

    fun all(): List<LocalXray> {
        if (!index.exists()) return emptyList()
        return try {
            val array = JSONArray(index.readText())
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                LocalXray(
                    id = o.optString("id"),
                    patientKey = o.optString("patientKey"),
                    patientName = o.optString("patientName"),
                    ipNumber = o.optString("ipNumber"),
                    dateTaken = o.optString("dateTaken"),
                    view = o.optString("view"),
                    notes = o.optString("notes"),
                    filePath = o.optString("filePath"),
                    filename = o.optString("filename"),
                    mediaType = o.optString("mediaType", "image"),
                    savedAt = o.optLong("savedAt")
                )
            }.filter { File(it.filePath).exists() }
        } catch (_: Exception) { emptyList() }
    }

    fun add(uri: Uri, patientKey: String, patientName: String, ip: String, date: String, view: String, notes: String, mediaType: String = "image"): LocalXray {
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
        context.contentResolver.openInputStream(uri).use { input ->
            requireNotNull(input) { "Unable to read selected image" }.use { source ->
                file.outputStream().use { target -> source.copyTo(target) }
            }
        }
        require(file.exists() && file.length() > 0L) { "The selected image could not be copied to app storage" }
        val item = LocalXray(id, patientKey, patientName, ip, date, view, notes, file.absolutePath, file.name, mediaType, System.currentTimeMillis())
        write(all().plus(item))
        return item
    }

    fun delete(id: String) {
        val remaining = all().filterNot { item ->
            if (item.id == id) { File(item.filePath).delete(); true } else false
        }
        write(remaining)
    }

    private fun write(items: List<LocalXray>) {
        val array = JSONArray()
        items.forEach { x ->
            array.put(JSONObject().apply {
                put("id", x.id); put("patientKey", x.patientKey); put("patientName", x.patientName)
                put("ipNumber", x.ipNumber); put("dateTaken", x.dateTaken); put("view", x.view)
                put("notes", x.notes); put("filePath", x.filePath); put("filename", x.filename)
                put("mediaType", x.mediaType); put("savedAt", x.savedAt)
            })
        }
        val temp = File(folder, "index.tmp")
        temp.writeText(array.toString())
        if (index.exists()) index.delete()
        temp.renameTo(index)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun XrayArchiveScreen(patientRows: List<Map<String, String>>) {
    val context = LocalContext.current
    val store = remember { LocalXrayStore(context) }
    val scope = rememberCoroutineScope()
    var records by remember { mutableStateOf(store.all()) }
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
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<LocalXray?>(null) }
    var videoPreview by remember { mutableStateOf<LocalXray?>(null) }
    var confirmDelete by remember { mutableStateOf<LocalXray?>(null) }

    fun field(p: Map<String, String>, vararg aliases: String): String {
        val wanted = aliases.map { it.lowercase().replace(Regex("[^a-z0-9]"), "") }.toSet()
        return p.entries.firstOrNull { (key, value) ->
            key.lowercase().replace(Regex("[^a-z0-9]"), "") in wanted && value.isNotBlank()
        }?.value.orEmpty()
    }
    fun patientName(p: Map<String, String>) = field(p, "Patient", "Patient Name", "Name", "Name of Patient", "Patient_Name").ifBlank { "Unnamed patient" }
    fun patientIp(p: Map<String, String>) = field(p, "IP_No", "IP No", "IP Number", "IP", "Inpatient Number")
    fun patientKey(p: Map<String, String>) = patientIp(p).ifBlank { patientName(p) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val patient = selectedPatient
        if (uri != null && patient != null) {
            busy = true
            error = null
            scope.launch {
                try {
                    val saved = withContext(Dispatchers.IO) {
                        store.add(uri, patientKey(patient), patientName(patient), patientIp(patient), date, view, notes)
                    }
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
                    withContext(Dispatchers.IO) {
                        store.add(uri, patientKey(patient), patientName(patient), patientIp(patient), date, "CT video", notes, "video")
                    }
                    records = withContext(Dispatchers.IO) { store.all() }
                    notes = ""
                } catch (e: Exception) { error = e.message ?: "Could not save CT video" }
                busy = false
            }
        }
    }

    val patientOptions = patientRows.distinctBy { patientKey(it) }.sortedBy { patientName(it) }
    val filtered = records.filter { record ->
        (archivePatientKey == null || record.patientKey == archivePatientKey) &&
            (query.isBlank() || "${record.patientName} ${record.ipNumber}".contains(query, true))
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
                    Text("Images are stored in this phone's private app storage. Export/backup the archive separately before uninstalling or clearing app data.", color = Color.Gray, style = MaterialTheme.typography.labelSmall)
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
                Text("${filtered.size} stored X-ray(s)", color = Color.Gray, style = MaterialTheme.typography.labelMedium)
            }
        }
        items(filtered, key = { it.id }) { x ->
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    if (x.mediaType == "video") {
                        Box(
                            Modifier.fillMaxWidth().height(190.dp).background(Color(0xFF102A40), RoundedCornerShape(12.dp))
                                .clickable { videoPreview = x },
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
                            Text("IP: ${x.ipNumber.ifBlank { "Not recorded" }}", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
                        }
                        AssistChip(onClick = { if (x.mediaType == "video") videoPreview = x else preview = x }, label = { Text(if (x.mediaType == "video") "CT video" else x.view) })
                    }
                    Text("${x.dateTaken} • ${x.filename}", color = Color.Gray, style = MaterialTheme.typography.labelSmall)
                    if (x.notes.isNotBlank()) Text(x.notes, modifier = Modifier.padding(top = 5.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { if (x.mediaType == "video") videoPreview = x else preview = x }) { Text(if (x.mediaType == "video") "Play video" else "View full image") }
                        TextButton(onClick = { confirmDelete = x }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                            Icon(Icons.Default.Delete, null); Text("Delete")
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
            onDismiss = { preview = null },
            onImageError = { error = "Image preview failed. Try a JPG or PNG copy." }
        )
    }
    videoPreview?.let { video ->
        VideoPlaybackDialog(video = video, onDismiss = { videoPreview = null })
    }
    confirmDelete?.let { x ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete this X-ray?") },
            text = { Text("This permanently deletes the locally stored image for ${x.patientName}.") },
            confirmButton = { TextButton(onClick = { store.delete(x.id); records = store.all(); confirmDelete = null }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } }
        )
    }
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


@Composable
private fun VideoPlaybackDialog(video: LocalXray, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val activity = remember(context) {
        var current = context
        while (current !is Activity && current is android.content.ContextWrapper) current = current.baseContext
        current as? Activity
    }
    var isPlaying by remember(video.id) { mutableStateOf(true) }
    var playbackSpeed by remember(video.id) { mutableFloatStateOf(1f) }
    var zoomReset by remember(video.id) { mutableIntStateOf(0) }
    val textureViewState = remember(video.id) { mutableStateOf<TextureView?>(null) }

    DisposableEffect(video.id, activity) {
        val previousOrientation = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose { activity?.requestedOrientation = previousOrientation }
    }

    val player = remember(video.id) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(File(video.filePath))))
            setPlaybackSpeed(1f)
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                textureViewState.value?.post {
                    val view = textureViewState.value ?: return@post
                    val fit = applyVideoFit(view, videoSize.width, videoSize.height, videoSize.unappliedRotationDegrees)
                    if (fit != null) view.setTransform(fit)
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            key(video.id, zoomReset) {
                AndroidView(
                    factory = { ctx ->
                        object : TextureView(ctx) {
                            var videoWidth = 0
                            var videoHeight = 0
                            var rotationDegrees = 0
                            val imageMatrix = Matrix()

                            fun fitVideo() {
                                if (videoWidth > 0 && videoHeight > 0 && width > 0 && height > 0) {
                                    val fit = applyVideoFit(this, videoWidth, videoHeight, rotationDegrees)
                                    if (fit != null) {
                                        imageMatrix.set(fit)
                                        setTransform(imageMatrix)
                                    }
                                }
                            }

                            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                                super.onSizeChanged(w, h, oldw, oldh)
                                fitVideo()
                            }

                            fun updateVideoSize(w: Int, h: Int, rotation: Int) {
                                videoWidth = w
                                videoHeight = h
                                rotationDegrees = rotation
                                fitVideo()
                            }

                            init {
                                textureViewState.value = this
                            }
                            var zoom = 1f
                            var lastX = 0f
                            var lastY = 0f
                            val scaleDetector = ScaleGestureDetector(ctx,
                                object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                                    override fun onScale(detector: ScaleGestureDetector): Boolean {
                                        val oldZoom = zoom
                                        zoom = (zoom * detector.scaleFactor).coerceIn(1f, 5f)
                                        val factor = zoom / oldZoom
                                        imageMatrix.postScale(factor, factor, detector.focusX, detector.focusY)
                                        setTransform(imageMatrix)
                                        return true
                                    }
                                }
                            )
                            init {
                                setOnTouchListener { view, event ->
                                    scaleDetector.onTouchEvent(event)
                                    when (event.actionMasked) {
                                        MotionEvent.ACTION_DOWN -> {
                                            lastX = event.x
                                            lastY = event.y
                                        }
                                        MotionEvent.ACTION_MOVE -> {
                                            if (event.pointerCount == 1 && !scaleDetector.isInProgress && zoom > 1f) {
                                                val dx = event.x - lastX
                                                val dy = event.y - lastY
                                                imageMatrix.postTranslate(dx, dy)
                                                setTransform(imageMatrix)
                                            }
                                            lastX = event.x
                                            lastY = event.y
                                        }
                                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.performClick()
                                    }
                                    true
                                }
                                player.setVideoTextureView(this)
                                val currentSize = player.videoSize
                                updateVideoSize(currentSize.width, currentSize.height, currentSize.unappliedRotationDegrees)
                            }
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }

            Column(
                Modifier.align(Alignment.TopStart).fillMaxWidth()
                    .background(Color(0x99000000)).padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(video.patientName, color = Color.White, fontWeight = FontWeight.Bold)
                        Text("${video.dateTaken} • CT video • IP: ${video.ipNumber}", color = Color.White, style = MaterialTheme.typography.labelSmall)
                    }
                    TextButton(onClick = onDismiss) { Text("Close", color = Color.White) }
                }
                Text("Pinch with two fingers to zoom • Drag to pan", color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
            }

            Row(
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Color(0xCC000000)).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                TextButton(onClick = {
                    if (isPlaying) player.pause() else player.play()
                    isPlaying = !isPlaying
                }) { Text(if (isPlaying) "Pause" else "Play", color = Color.White) }
                Text("Speed", color = Color.White, style = MaterialTheme.typography.labelMedium)
                listOf(1f, 1.5f, 2f).forEach { speed ->
                    FilterChip(
                        selected = playbackSpeed == speed,
                        onClick = {
                            playbackSpeed = speed
                            player.setPlaybackSpeed(speed)
                        },
                        label = { Text(if (speed == 1f) "1×" else "${speed}×") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color(0xFFB8D9E8),
                            selectedLabelColor = Color(0xFF102A40),
                            labelColor = Color.White
                        )
                    )
                }
                TextButton(onClick = { zoomReset++ }) { Text("Reset zoom", color = Color.White) }
            }
        }
    }
}

private fun applyVideoFit(view: TextureView, width: Int, height: Int, rotationDegrees: Int): Matrix? {
    if (width <= 0 || height <= 0 || view.width <= 0 || view.height <= 0) return null
    val rotated = rotationDegrees % 180 != 0
    val videoWidth = if (rotated) height.toFloat() else width.toFloat()
    val videoHeight = if (rotated) width.toFloat() else height.toFloat()
    val source = RectF(0f, 0f, videoWidth, videoHeight)
    val destination = RectF(0f, 0f, view.width.toFloat(), view.height.toFloat())
    val fit = Matrix()
    fit.setRectToRect(source, destination, Matrix.ScaleToFit.CENTER)
    return fit
}
