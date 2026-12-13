package com.wardmanagement.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.Tab as MaterialTab
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val Navy = Color(0xFF12304A)
private val Teal = Color(0xFF087E8B)
private val Pale = Color(0xFFF3F7FA)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme(colorScheme = lightColorScheme(primary = Navy, secondary = Teal, background = Pale)) { WardApp() } }
    }
}

private enum class Tab(val label: String) { HOME("Home"), PATIENTS("Patients"), TASKS("Investigations"), XRAYS("X-rays"), CENSUS("Census"), REPORTS("Reports") }

@Composable
private fun WardApp() {
    val context = LocalContext.current
    val store = remember { WardLocalStore(context) }
    val initialLoad = remember { runCatching { store.load() } }
    var sheets by remember { mutableStateOf<WardSheets>(initialLoad.getOrElse { emptyMap() }) }
    var loadError by remember { mutableStateOf(initialLoad.exceptionOrNull()?.message) }
    var tab by remember { mutableStateOf(Tab.HOME) }
    var config by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember {
        mutableStateOf(loadError ?: if (sheets.isEmpty()) "Import your ward Excel workbook to get started." else "Local workbook loaded • Offline mode")
    }
    var telegramStatus by remember { mutableStateOf(TelegramConfigStore.status(context)) }
    var includePatientDetailsInCaption by remember {
        mutableStateOf(TelegramConfigStore.includePatientDetailsInCaption(context))
    }
    val scope = rememberCoroutineScope()
    val workbookSaveMutex = remember { Mutex() }
    LaunchedEffect(config) {
        if (config) {
            telegramStatus = TelegramConfigStore.status(context)
            includePatientDetailsInCaption = TelegramConfigStore.includePatientDetailsInCaption(context)
        }
    }
    val namedPatients = sheets["Ward_Census_Master"] ?: sheets["Patient_Register"]
    val detectedPatients = sheets.entries
        .filter { (_, rows) -> rows.isNotEmpty() }
        .maxByOrNull { (_, rows) ->
            val headers = rows.first().keys.map { it.trim().lowercase().replace(Regex("[^a-z0-9]"), "") }.toSet()
            (if (headers.any { it in setOf("patient", "patientname", "name", "nameofpatient") }) 3 else 0) +
            (if (headers.any { it in setOf("ip", "ipno", "ipnumber", "ipnoofpatient", "inpatientnumber") }) 2 else 0) +
            (if (headers.any { it in setOf("ward", "wardbed", "bed", "unit") }) 1 else 0)
        }?.value
    val patients = namedPatients?.takeIf { it.isNotEmpty() } ?: detectedPatients.orEmpty()
    val patientSheet = listOf("Ward_Census_Master", "Patient_Register").firstOrNull { sheets.containsKey(it) }
        ?: sheets.entries.firstOrNull { it.value === patients || it.value == patients }?.key ?: "Patient_Register"
    val investigationSheet = listOf("Master_Log", "Investigations").firstOrNull { sheets.containsKey(it) } ?: "Master_Log"
    val investigations = sheets[investigationSheet].orEmpty()
    val census = sheets["Ward_Census_Master"] ?: patients

    fun persistSheet(sheetName: String, rows: List<Map<String, String>>) {
        if (loadError != null) {
            message = "Import a valid workbook before editing; the unreadable original file has not been overwritten."
            return
        }
        val updated = sheets.toMutableMap()
        updated[sheetName] = rows
        sheets = updated
        message = "Saving changes locally…"
        scope.launch {
            try {
                workbookSaveMutex.withLock {
                    // Read the latest state only after acquiring the lock. Rapid edits
                    // may queue multiple saves; an older snapshot must never overwrite a newer one.
                    val latest = sheets.toMap()
                    withContext(Dispatchers.IO) { store.save(latest) }
                }
                message = "Changes saved locally • Offline mode"
            } catch (e: Exception) {
                message = "Local save failed: ${e.message ?: "Storage error"}"
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    val imported = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { WardXlsx.read(it) }
                            ?: error("Unable to open the selected workbook")
                    }
                    workbookSaveMutex.withLock {
                        withContext(Dispatchers.IO) { store.save(imported) }
                        // Publish the imported state before releasing the save lock;
                        // queued edits must not write the previous workbook over it.
                        sheets = imported
                    }
                    loadError = null
                    message = "Imported ${imported.size} worksheet(s) • Saved locally"
                } catch (e: Exception) {
                    message = "Import failed: ${e.message ?: "Invalid workbook"}"
                } finally { busy = false }
            }
        }
    }

    val telegramConfigLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                            TelegramConfigStore.importConfig(context, it.readText())
                        } ?: error("Unable to read Telegram JSON configuration")
                    }
                    telegramStatus = TelegramConfigStore.status(context)
                    includePatientDetailsInCaption = TelegramConfigStore.includePatientDetailsInCaption(context)
                    message = "Telegram session imported and encrypted on this device."
                } catch (e: Exception) {
                    message = "Telegram configuration import failed: ${e.message ?: "Invalid JSON"}"
                } finally { busy = false }
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    ) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { WardXlsx.write(it, sheets) }
                            ?: error("Unable to create the Excel file")
                    }
                    message = "Excel workbook exported successfully"
                } catch (e: Exception) {
                    message = "Export failed: ${e.message ?: "Could not write workbook"}"
                } finally { busy = false }
            }
        }
    }


    val investigationCsvExporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) {
            busy = true
            val rowsToExport = investigations.toList()
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { writeInvestigationCsv(it, rowsToExport) }
                            ?: error("Unable to create the investigation CSV file")
                    }
                    message = "Exported " + rowsToExport.size + " investigation row(s) to CSV."
                } catch (e: Exception) {
                    message = "Investigation CSV export failed: " + (e.message ?: "Could not write CSV")
                } finally { busy = false }
            }
        }
    }

    Scaffold(
        containerColor = Pale,
        topBar = {
            TopAppBarCompat(
                title = "Ward Manager",
                subtitle = "Offline • Local Excel workbook",
                onSettings = { config = true },
                onRefresh = { if (sheets.isNotEmpty()) exportLauncher.launch("Ward_Manager_Backup.xlsx") else config = true },
                busy = busy
            )
        },
        bottomBar = {
            NavigationBar(containerColor = Color.White) {
                Tab.values().forEach { item ->
                    NavigationBarItem(
                        selected = tab == item,
                        onClick = { tab = item },
                        icon = { Icon(when(item) {
                            Tab.HOME -> Icons.Default.Dashboard
                            Tab.PATIENTS -> Icons.Default.Groups
                            Tab.TASKS -> Icons.Default.Science
                            Tab.XRAYS -> Icons.Default.Image
                            Tab.CENSUS -> Icons.Default.Assessment
                            Tab.REPORTS -> Icons.Default.Description
                        }, contentDescription = item.label) },
                        label = { Text(item.label, maxLines = 1) }
                    )
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
            if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.labelMedium, color = Teal, modifier = Modifier.padding(vertical = 8.dp))
            when(tab) {
                Tab.HOME -> HomeScreen(patients, investigations, onPatients = { tab = Tab.PATIENTS }, onTasks = { tab = Tab.TASKS }, onRefresh = { if (sheets.isNotEmpty()) exportLauncher.launch("Ward_Manager_Backup.xlsx") else config = true })
                Tab.PATIENTS -> PatientScreen(patients, onRowsChanged = { persistSheet(patientSheet, it) })
                Tab.TASKS -> InvestigationScreen(
                    investigations,
                    onRowsChanged = { persistSheet(investigationSheet, it) },
                    onExportCsv = { investigationCsvExporter.launch("Ward_Manager_Investigations.csv") }
                )
                Tab.XRAYS -> XrayArchiveScreen(patients)
                Tab.CENSUS -> CensusScreen(census)
                Tab.REPORTS -> ReportsScreen(patients, investigations)
            }
        }
    }

    if (loadError != null) {
        AlertDialog(
            onDismissRequest = { },
            title = { Text("Local workbook needs recovery") },
            text = { Text(loadError ?: "The saved workbook could not be read. Import a valid Excel backup. The original local data file will not be overwritten until the import succeeds.") },
            confirmButton = {
                TextButton(onClick = {
                    importLauncher.launch(arrayOf(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                        "application/vnd.ms-excel"
                    ))
                }, enabled = !busy) { Text("Choose recovery workbook") }
            }
        )
    }

    if (config) {
        AlertDialog(
            onDismissRequest = { config = false },
            title = { Text("Settings & local data") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                    Text("Excel workbook")
                    Text("Import an existing .xlsx workbook or export a backup of the data stored on this phone.", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { config = false; importLauncher.launch(arrayOf("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/vnd.ms-excel")) }, modifier = Modifier.fillMaxWidth(), enabled = !busy) {
                        Icon(Icons.Default.FileOpen, null); Spacer(Modifier.width(8.dp)); Text("Import Excel workbook")
                    }
                    OutlinedButton(onClick = { config = false; if (sheets.isNotEmpty() && loadError == null) exportLauncher.launch("Ward_Manager_Backup.xlsx") }, modifier = Modifier.fillMaxWidth(), enabled = !busy && sheets.isNotEmpty() && loadError == null) {
                        Icon(Icons.Default.FileDownload, null); Spacer(Modifier.width(8.dp)); Text("Export Excel workbook")
                    }
                    HorizontalDivider()
                    Text("Telegram media backup", fontWeight = FontWeight.SemiBold)
                    Text("Status: $telegramStatus", color = Teal, style = MaterialTheme.typography.bodySmall)
                    Text("Import a Telethon StringSession JSON file. The API hash and session are encrypted with Android Keystore; the JSON is not copied into app storage.", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { config = false; telegramConfigLauncher.launch(arrayOf("application/json", "text/json", "text/plain")) }, modifier = Modifier.fillMaxWidth(), enabled = !busy) {
                        Icon(Icons.Default.VpnKey, null); Spacer(Modifier.width(8.dp)); Text("Import Telethon JSON")
                    }
                    OutlinedButton(onClick = {
                        val credentials = TelegramConfigStore.telethonCredentials(context, requireAutoUpload = false)
                        if (credentials == null) {
                            message = "Import a Telethon JSON configuration first."
                        } else {
                            busy = true
                            scope.launch {
                                try {
                                    val result = withContext(Dispatchers.IO) { TelethonRuntime.testConnection(context, credentials) }
                                    message = "Telethon connected • $result"
                                } catch (e: Exception) {
                                    message = "Telethon connection failed: ${e.message ?: "Unknown error"}"
                                } finally { busy = false }
                            }
                        }
                    }, modifier = Modifier.fillMaxWidth(), enabled = !busy && telegramStatus.contains("Telethon")) {
                        Icon(Icons.Default.CloudDone, null); Spacer(Modifier.width(8.dp)); Text("Test Telegram connection")
                    }
                    OutlinedButton(onClick = {
                        TelegramConfigStore.clearTelethon(context)
                        telegramStatus = TelegramConfigStore.status(context)
                        message = "Telethon session removed from this device."
                    }, modifier = Modifier.fillMaxWidth(), enabled = !busy && telegramStatus.contains("Telethon")) {
                        Icon(Icons.Default.Delete, null); Spacer(Modifier.width(8.dp)); Text("Remove Telethon session")
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Include patient details in Telegram captions", fontWeight = FontWeight.SemiBold)
                            Text(
                                "OFF by default. When enabled, patient name, age, sex, IP number and notes are sent with the media.",
                                color = Color.Gray,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Switch(
                            checked = includePatientDetailsInCaption,
                            onCheckedChange = {
                                includePatientDetailsInCaption = it
                                TelegramConfigStore.setIncludePatientDetailsInCaption(context, it)
                            },
                            enabled = !busy
                        )
                    }
                    Text("Single-device mode • No separate upload server. Telethon runs inside the APK.", color = Teal, style = MaterialTheme.typography.labelSmall)
                }
            },
            confirmButton = { TextButton(onClick = { config = false }) { Text("Close") } }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TopAppBarCompat(title: String, subtitle: String, onSettings: () -> Unit, onRefresh: () -> Unit, busy: Boolean) {
    Column(Modifier.fillMaxWidth().background(Navy).padding(horizontal = 18.dp, vertical = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(subtitle, color = Color(0xFFD4E4EF), style = MaterialTheme.typography.labelSmall)
            }
            IconButton(onClick = onRefresh, enabled = !busy) { Icon(Icons.Default.Sync, null, tint = Color.White) }
            IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, null, tint = Color.White) }
        }
    }
}

@Composable
private fun HomeScreen(patients: List<Map<String,String>>, tasks: List<Map<String,String>>, onPatients: () -> Unit, onTasks: () -> Unit, onRefresh: () -> Unit) {
    val active = patients.count { rowValue(it, "Outcome", "Status").let { status -> status.isBlank() || status.equals("Admitted", true) || status.equals("Active", true) } }
    val pending = tasks.count { !isTaskComplete(it) }
    val overdue = tasks.count { isTaskOverdue(it) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
        item {
            Text("Good day", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Navy)
            Text("Your ward at a glance", color = Color.Gray)
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricCard("Inpatients", active.toString(), Icons.Default.Groups, Modifier.weight(1f))
                MetricCard("Pending reports", pending.toString(), Icons.Default.PendingActions, Modifier.weight(1f))
            }
        }
        if (overdue > 0) item {
            MetricCard("Overdue reports", overdue.toString(), Icons.Default.Warning, Modifier.fillMaxWidth())
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text("Quick actions", fontWeight = FontWeight.Bold, color = Navy)
                    Spacer(Modifier.height(12.dp))
                    ActionRow("Patient register", "View admitted patients", Icons.Default.People, onPatients)
                    ActionRow("Investigation tracker", "Pending, due and overdue reports", Icons.Default.Science, onTasks)
                    ActionRow("Refresh data", "Export an Excel backup", Icons.Default.Sync, onRefresh)
                }
            }
        }
        item { Text("Ward overview", fontWeight = FontWeight.Bold, color = Navy) }
        items(patients.groupBy { rowValue(it, "Ward", "Ward/Bed", "Unit").ifBlank { "Unassigned" } }.toList()) { (ward, rows) ->
            Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(ward, fontWeight = FontWeight.SemiBold)
                    Text(rows.size.toString(), color = Teal, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun MetricCard(label: String, value: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier = Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(16.dp)) {
            Icon(icon, null, tint = Teal)
            Spacer(Modifier.height(12.dp))
            Text(value, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = Navy)
            Text(label, color = Color.Gray, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ActionRow(title: String, desc: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = Teal, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) { Text(title, fontWeight = FontWeight.SemiBold); Text(desc, color = Color.Gray, style = MaterialTheme.typography.bodySmall) }
        Icon(Icons.Default.ChevronRight, null, tint = Color.Gray)
    }
}

private fun normalizedKey(value: String) = value.lowercase().replace(Regex("[^a-z0-9]"), "")
private fun rowValue(row: Map<String, String>, vararg aliases: String): String {
    val keys = aliases.map(::normalizedKey).toSet()
    return row.entries.firstOrNull { normalizedKey(it.key) in keys }?.value.orEmpty()
}
private fun existingHeader(rows: List<Map<String, String>>, vararg aliases: String): String {
    val keys = aliases.map(::normalizedKey).toSet()
    return rows.flatMap { it.keys }.firstOrNull { normalizedKey(it) in keys } ?: aliases.first()
}
private fun patientDisplay(row: Map<String,String>) = rowValue(row, "Patient", "Patient Name", "Name", "Name of Patient").ifBlank { "Patient" }
private fun patientIpDisplay(row: Map<String,String>) = rowValue(row, "IP_No", "IP No", "IP Number", "IP", "Inpatient Number")

private fun isTaskComplete(row: Map<String, String>): Boolean = InvestigationDates.isComplete(row)

private fun isTaskOverdue(row: Map<String, String>, today: java.time.LocalDate = java.time.LocalDate.now()): Boolean =
    InvestigationDates.isOverdue(row, today)

private fun writeInvestigationCsv(output: java.io.OutputStream, rows: List<Map<String, String>>) {
    val headers = rows.flatMap { it.keys }.distinct()
    fun escape(value: String): String {
        val firstMeaningful = value.dropWhile { it.isWhitespace() }.firstOrNull()
        val safe = if (firstMeaningful in setOf('=', '+', '-', '@', '\t', '\r')) "'$value" else value
        return "\"" + safe.replace("\"", "\"\"") + "\""
    }
    output.bufferedWriter(Charsets.UTF_8).use { writer ->
        writer.write(headers.joinToString(",") { escape(it) })
        writer.newLine()
        rows.forEach { row ->
            writer.write(headers.joinToString(",") { escape(row[it].orEmpty()) })
            writer.newLine()
        }
    }
}

@Composable
private fun PatientScreen(rows: List<Map<String,String>>, onRowsChanged: (List<Map<String,String>>) -> Unit) {
    var query by remember { mutableStateOf("") }
    var ward by remember { mutableStateOf("All wards") }
    var editing by remember { mutableStateOf<Map<String,String>?>(null) }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Map<String,String>?>(null) }
    val wards = listOf("All wards") + rows.map { rowValue(it, "Ward", "Ward/Bed", "Unit") }.filter(String::isNotBlank).distinct().sorted()
    val filtered = rows.filter { row ->
        val searchable = listOf(patientDisplay(row), patientIpDisplay(row), rowValue(row, "Diagnosis", "Dx"), rowValue(row, "Ward", "Ward/Bed")).joinToString(" ")
        searchable.contains(query, true) && (ward == "All wards" || rowValue(row, "Ward", "Ward/Bed", "Unit") == ward)
    }
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(query, { query = it }, modifier = Modifier.weight(1f), label = { Text("Search name / IP / diagnosis") }, leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true)
            Spacer(Modifier.width(8.dp))
            FilledIconButton(onClick = { adding = true }) { Icon(Icons.Default.PersonAdd, "Add patient") }
        }
        Spacer(Modifier.height(8.dp))
        ScrollableTabRow(selectedTabIndex = wards.indexOf(ward).coerceAtLeast(0), edgePadding = 0.dp) { wards.forEach { w -> MaterialTab(selected = ward == w, onClick = { ward = w }, text = { Text(w) }) } }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
            items(filtered) { p ->
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(patientDisplay(p), fontWeight = FontWeight.Bold, color = Navy)
                                Text("IP: ${patientIpDisplay(p).ifBlank { "—" }}  •  ${rowValue(p, "Ward", "Ward/Bed").ifBlank { "—" }}", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
                            }
                            IconButton(onClick = { editing = p }) { Icon(Icons.Default.Edit, "Edit patient") }
                        }
                        Text(rowValue(p, "Diagnosis", "Dx"), style = MaterialTheme.typography.bodyMedium)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            val outcome = rowValue(p, "Outcome", "Status")
                            if (!outcome.equals("Discharged", true)) TextButton(onClick = {
                                val updated = p.toMutableMap()
                                val outcomeKey = existingHeader(rows, "Outcome", "Status")
                                updated[outcomeKey] = "Discharged"
                                val dischargeKey = existingHeader(rows, "Discharge_Date", "Date Discharged")
                                if (updated[dischargeKey].isNullOrBlank()) updated[dischargeKey] = java.time.LocalDate.now().toString()
                                onRowsChanged(rows.map { if (it === p) updated else it })
                            }) { Text("Discharge") }
                            TextButton(onClick = { deleting = p }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Delete") }
                        }
                    }
                }
            }
            if (filtered.isEmpty()) item { EmptyState("No patients found. Use + to add a patient or import an Excel workbook.") }
        }
    }
    if (adding || editing != null) {
        val source = editing.orEmpty()
        val fields = listOf(
            "Patient name" to rowValue(source, "Patient", "Patient Name", "Name", "Name of Patient"),
            "IP number" to patientIpDisplay(source),
            "Age" to rowValue(source, "Age"),
            "Sex" to rowValue(source, "Sex", "Gender"),
            "Ward" to rowValue(source, "Ward", "Unit"),
            "Bed" to rowValue(source, "Bed", "Bed No"),
            "Diagnosis" to rowValue(source, "Diagnosis", "Dx"),
            "Admission date" to rowValue(source, "Admission_Date", "Date of Admission", "DOA"),
            "Outcome" to rowValue(source, "Outcome", "Status").ifBlank { "Admitted" }
        )
        RecordEditorDialog(
            title = if (adding) "Add patient" else "Edit patient",
            fields = fields,
            onDismiss = { adding = false; editing = null },
            onSave = { values ->
                val newRow = source.toMutableMap()
                val aliases = listOf(
                    listOf("Patient", "Patient Name", "Name", "Name of Patient"),
                    listOf("IP_No", "IP No", "IP Number", "IP", "Inpatient Number"),
                    listOf("Age"), listOf("Sex", "Gender"), listOf("Ward", "Unit"), listOf("Bed", "Bed No"),
                    listOf("Diagnosis", "Dx"), listOf("Admission_Date", "Date of Admission", "DOA"), listOf("Outcome", "Status")
                )
                fields.forEachIndexed { index, field ->
                    val key = existingHeader(rows, *aliases[index].toTypedArray())
                    if (values[index].isNotBlank() || index == 0) newRow[key] = values[index]
                }
                val updated = if (adding) rows + newRow else rows.map { if (it === source) newRow else it }
                onRowsChanged(updated)
                adding = false; editing = null
            }
        )
    }
    deleting?.let { p ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete patient?") },
            text = { Text("This removes ${patientDisplay(p)} from the patient register. This cannot be undone.") },
            confirmButton = { TextButton(onClick = { onRowsChanged(rows.filterNot { it === p }); deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun InvestigationScreen(
    rows: List<Map<String,String>>,
    onRowsChanged: (List<Map<String,String>>) -> Unit,
    onExportCsv: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var statusFilter by remember { mutableStateOf("All") }
    var editing by remember { mutableStateOf<Map<String,String>?>(null) }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Map<String,String>?>(null) }
    val statuses = listOf("All", "Overdue", "Pending", "Sample collected", "Sent", "Report received", "Completed")
    val filtered = rows.filter { r ->
        val status = rowValue(r, "Status").ifBlank { "Pending" }
        val statusMatches = when (statusFilter) {
            "All" -> true
            "Overdue" -> isTaskOverdue(r)
            else -> status.equals(statusFilter, true)
        }
        listOf(patientDisplay(r), patientIpDisplay(r), rowValue(r, "Task_or_Test", "Task", "Test"), rowValue(r, "Ward/Bed", "Ward"), status).joinToString(" ").contains(query, true) &&
            statusMatches
    }.sortedWith(compareByDescending<Map<String, String>> { isTaskOverdue(it) })
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(query, { query = it }, modifier = Modifier.weight(1f), label = { Text("Search patient / investigation") }, leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true)
            Spacer(Modifier.width(8.dp))
            FilledIconButton(onClick = { adding = true }) { Icon(Icons.Default.Add, "Add investigation") }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onExportCsv) {
                Icon(Icons.Default.FileDownload, null)
                Spacer(Modifier.width(6.dp))
                Text("Export CSV")
            }
        }
        ScrollableTabRow(selectedTabIndex = statuses.indexOf(statusFilter), edgePadding = 0.dp) {
            statuses.forEach { s -> MaterialTab(selected = statusFilter == s, onClick = { statusFilter = s }, text = { Text(s) }) }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
            items(filtered) { r ->
                val status = rowValue(r, "Status").ifBlank { "Pending" }
                val overdue = isTaskOverdue(r)
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(patientDisplay(r), fontWeight = FontWeight.Bold, color = Navy)
                                Text("IP: ${patientIpDisplay(r)}", color = Color.Gray, style = MaterialTheme.typography.labelSmall)
                            }
                            AssistChip(
                                onClick = { editing = r },
                                label = { Text(if (overdue) "Overdue" else status) },
                                colors = if (overdue) AssistChipDefaults.assistChipColors(
                                    labelColor = MaterialTheme.colorScheme.error
                                ) else AssistChipDefaults.assistChipColors()
                            )
                        }
                        Text(rowValue(r, "Task_or_Test", "Task", "Test"), color = Navy, fontWeight = FontWeight.SemiBold)
                        Text("${rowValue(r, "Ward/Bed", "Ward")}  •  Due: ${rowValue(r, "Expected_Report_Date", "Expected Date")}", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = { editing = r }) { Text("Update") }
                            TextButton(onClick = { deleting = r }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Delete") }
                        }
                    }
                }
            }
            if (filtered.isEmpty()) item { EmptyState("No matching investigations. Use + to add a task.") }
        }
    }
    if (adding || editing != null) {
        val source = editing.orEmpty()
        val fields = listOf(
            "Patient" to patientDisplay(source).takeUnless { it == "Patient" }.orEmpty(),
            "IP number" to patientIpDisplay(source),
            "Ward / Bed" to rowValue(source, "Ward/Bed", "Ward"),
            "Investigation / Task" to rowValue(source, "Task_or_Test", "Task", "Test"),
            "Type" to rowValue(source, "Type"),
            "Date ordered (YYYY-MM-DD)" to rowValue(source, "Date_Ordered", "Date Ordered"),
            "Priority" to rowValue(source, "Priority").ifBlank { "Routine" },
            "Expected report date" to rowValue(source, "Expected_Report_Date", "Expected Date"),
            "Status" to rowValue(source, "Status").ifBlank { "Pending" },
            "Result / Notes" to rowValue(source, "Result", "Notes", "Report")
        )
        RecordEditorDialog(
            title = if (adding) "Add investigation" else "Update investigation",
            fields = fields,
            onDismiss = { adding = false; editing = null },
            onSave = { values ->
                val aliases = listOf(
                    listOf("Patient", "Patient Name", "Name"), listOf("IP_No", "IP No", "IP Number", "IP"),
                    listOf("Ward/Bed", "Ward", "Bed"), listOf("Task_or_Test", "Task", "Test"),
                    listOf("Type"), listOf("Date_Ordered", "Date Ordered"), listOf("Priority"),
                    listOf("Expected_Report_Date", "Expected Date"), listOf("Status"),
                    listOf("Result", "Notes", "Report")
                )
                val newRow = source.toMutableMap()
                fields.forEachIndexed { i, f ->
                    val key = existingHeader(rows, *aliases[i].toTypedArray())
                    if (values[i].isNotBlank()) newRow[key] = values[i]
                }
                onRowsChanged(if (adding) rows + newRow else rows.map { if (it === source) newRow else it })
                adding = false; editing = null
            }
        )
    }
    deleting?.let { r ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete investigation?") },
            text = { Text("${rowValue(r, "Task_or_Test", "Task", "Test")} for ${patientDisplay(r)} will be removed.") },
            confirmButton = { TextButton(onClick = { onRowsChanged(rows.filterNot { it === r }); deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun RecordEditorDialog(
    title: String,
    fields: List<Pair<String,String>>,
    onDismiss: () -> Unit,
    onSave: (List<String>) -> Unit
) {
    val values = remember(title, fields) { fields.map { it.second }.toMutableStateList() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                fields.forEachIndexed { index, field ->
                    OutlinedTextField(
                        value = values[index],
                        onValueChange = { values[index] = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(field.first) },
                        singleLine = field.first !in listOf("Diagnosis", "Result / Notes")
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(values.toList()) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun CensusScreen(rows: List<Map<String,String>>) {
    val active = rows.filter { rowValue(it, "Outcome", "Status").let { status -> status.isBlank() || status.equals("Admitted", true) || status.equals("Active", true) } }
    Column {
        Text("Current inpatient census", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Navy)
        Text("${active.size} patients listed", color = Color.Gray)
        Spacer(Modifier.height(10.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(active) { p ->
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) { Text(patientDisplay(p), fontWeight = FontWeight.SemiBold); Text(patientIpDisplay(p), color = Color.Gray, style = MaterialTheme.typography.bodySmall) }
                        Text(rowValue(p, "Ward", "Ward/Bed", "Unit"), color = Teal, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportsScreen(patients: List<Map<String,String>>, tasks: List<Map<String,String>>) {
    val wards = patients.groupBy { rowValue(it, "Ward", "Ward/Bed", "Unit").ifBlank { "Unassigned" } }
    val pending = tasks.count { !isTaskComplete(it) }
    val overdue = tasks.count { isTaskOverdue(it) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Text("Reports & summaries", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Navy) }
        item { MetricCard("Patients in register", patients.size.toString(), Icons.Default.Groups) }
        item { MetricCard("Currently admitted", patients.count { rowValue(it, "Outcome", "Status").let { s -> s.isBlank() || s.equals("Admitted", true) || s.equals("Active", true) } }.toString(), Icons.Default.LocalHospital) }
        item { MetricCard("Pending investigations", pending.toString(), Icons.Default.Science) }
        item { MetricCard("Overdue investigations", overdue.toString(), Icons.Default.Warning) }
        item { Text("Ward distribution", fontWeight = FontWeight.Bold) }
        items(wards.toList()) { (ward, list) ->
            Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween) { Text(ward.ifBlank { "Unassigned" }); Text(list.size.toString(), color = Teal, fontWeight = FontWeight.Bold) }
            }
        }
        item { Text("Report summaries are generated from the locally imported workbook. Export the workbook to preserve your data.", color = Color.Gray, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun EmptyState(text: String) { Box(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) { Text(text, color = Color.Gray) } }
