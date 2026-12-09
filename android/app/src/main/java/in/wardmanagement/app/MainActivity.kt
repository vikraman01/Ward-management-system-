package com.wardmanagement.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.Tab as MaterialTab
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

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
    var tab by remember { mutableStateOf(Tab.HOME) }
    var config by remember { mutableStateOf(false) }
    var endpoint by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("Connect your Google Apps Script deployment to load live ward data.") }
    var patients by remember { mutableStateOf(listOf<Map<String, String>>()) }
    var investigations by remember { mutableStateOf(listOf<Map<String, String>>()) }
    var census by remember { mutableStateOf(listOf<Map<String, String>>()) }
    val scope = rememberCoroutineScope()

    fun refresh() {
        if (endpoint.isBlank() || token.isBlank()) { config = true; return }
        busy = true
        scope.launch {
            try {
                patients = SheetsApi(endpoint, token).list("Ward_Census_Master")
                investigations = SheetsApi(endpoint, token).list("Master_Log")
                census = patients
                message = "Synced successfully"
            } catch (e: Exception) { message = "Sync failed: ${e.message}" }
            busy = false
        }
    }

    Scaffold(
        containerColor = Pale,
        topBar = {
            TopAppBarCompat(
                title = "Ward Manager",
                subtitle = "Department of Respiratory Medicine",
                onSettings = { config = true },
                onRefresh = { refresh() },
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
                Tab.HOME -> HomeScreen(patients, investigations, onPatients = { tab = Tab.PATIENTS }, onTasks = { tab = Tab.TASKS }, onRefresh = ::refresh)
                Tab.PATIENTS -> PatientScreen(patients)
                Tab.TASKS -> InvestigationScreen(investigations)
                Tab.XRAYS -> XrayArchiveScreen(patients)
                Tab.CENSUS -> CensusScreen(census)
                Tab.REPORTS -> ReportsScreen(patients, investigations)
            }
        }
    }

    if (config) {
        AlertDialog(
            onDismissRequest = { config = false },
            title = { Text("Connect Google Sheets") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Paste the Apps Script Web App URL and access token.")
                    OutlinedTextField(endpoint, { endpoint = it }, label = { Text("Web App URL") }, singleLine = true)
                    OutlinedTextField(token, { token = it }, label = { Text("Access token") }, singleLine = true)
                }
            },
            confirmButton = { TextButton(onClick = { config = false; refresh() }) { Text("Save & sync") } },
            dismissButton = { TextButton(onClick = { config = false }) { Text("Cancel") } }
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
    val active = patients.count { it["Outcome"].isNullOrBlank() || it["Outcome"].equals("Admitted", true) }
    val pending = tasks.count { it["Status"].isNullOrBlank() || (!it["Status"].equals("Done", true) && !it["Status"].equals("Completed", true)) }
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
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text("Quick actions", fontWeight = FontWeight.Bold, color = Navy)
                    Spacer(Modifier.height(12.dp))
                    ActionRow("Patient register", "View admitted patients", Icons.Default.People, onPatients)
                    ActionRow("Investigation tracker", "Pending, due and overdue reports", Icons.Default.Science, onTasks)
                    ActionRow("Refresh data", "Synchronise with Google Sheets", Icons.Default.Sync, onRefresh)
                }
            }
        }
        item { Text("Ward overview", fontWeight = FontWeight.Bold, color = Navy) }
        items(patients.groupBy { it["Ward"].orEmpty().ifBlank { "Unassigned" } }.toList()) { (ward, rows) ->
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

@Composable
private fun PatientScreen(rows: List<Map<String,String>>) {
    var query by remember { mutableStateOf("") }
    var ward by remember { mutableStateOf("All wards") }
    val wards = listOf("All wards") + rows.mapNotNull { it["Ward"]?.takeIf(String::isNotBlank) }.distinct().sorted()
    val filtered = rows.filter { row ->
        val text = listOf("Patient", "Name", "IP_No", "IP", "Diagnosis").joinToString(" ") { row[it].orEmpty() }
        text.contains(query, true) && (ward == "All wards" || row["Ward"] == ward)
    }
    Column {
        OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Search name / IP number") }, leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true)
        Spacer(Modifier.height(8.dp))
        ScrollableTabRow(selectedTabIndex = wards.indexOf(ward).coerceAtLeast(0), edgePadding = 0.dp) { wards.forEach { w -> MaterialTab(selected = ward == w, onClick = { ward = w }, text = { Text(w) }) } }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
            items(filtered) { p ->
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Text(p["Patient"] ?: p["Name"] ?: p["D"] ?: "Patient", fontWeight = FontWeight.Bold, color = Navy)
                        Text("IP: ${p["IP_No"] ?: p["IP"] ?: "—"}  •  ${p["Ward"] ?: "—"}", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
                        Text(p["Diagnosis"] ?: p["Dx"] ?: "", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (filtered.isEmpty()) item { EmptyState("No patients found") }
        }
    }
}

@Composable
private fun InvestigationScreen(rows: List<Map<String,String>>) {
    var query by remember { mutableStateOf("") }
    val filtered = rows.filter { r -> listOf("Patient","Task_or_Test","Task","Ward/Bed","Status","IP_No").joinToString(" ") { r[it].orEmpty() }.contains(query, true) }
    Column {
        OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Search patient or investigation") }, leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
            items(filtered) { r ->
                val status = r["Status"].orEmpty().ifBlank { "Pending" }
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(r["Patient"].orEmpty(), fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            AssistChip(onClick = {}, label = { Text(status) })
                        }
                        Text(r["Task_or_Test"] ?: r["Task"] ?: "", color = Navy)
                        Text("${r["Ward/Bed"].orEmpty()}  •  Due: ${r["Expected_Report_Date"].orEmpty()}", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (filtered.isEmpty()) item { EmptyState("No investigation records. Connect your sheet or add records in Google Sheets.") }
        }
    }
}

@Composable
private fun CensusScreen(rows: List<Map<String,String>>) {
    val active = rows.filter { it["Outcome"].isNullOrBlank() || it["Outcome"].equals("Admitted", true) }
    Column {
        Text("Current inpatient census", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Navy)
        Text("${active.size} patients listed", color = Color.Gray)
        Spacer(Modifier.height(10.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(active) { p ->
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) { Text(p["Patient"].orEmpty(), fontWeight = FontWeight.SemiBold); Text(p["IP_No"].orEmpty(), color = Color.Gray, style = MaterialTheme.typography.bodySmall) }
                        Text(p["Ward"].orEmpty(), color = Teal, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportsScreen(patients: List<Map<String,String>>, tasks: List<Map<String,String>>) {
    val wards = patients.groupBy { it["Ward"].orEmpty() }
    val pending = tasks.count { it["Status"].isNullOrBlank() || it["Status"].equals("Pending", true) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Text("Reports & summaries", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Navy) }
        item { MetricCard("Patients in register", patients.size.toString(), Icons.Default.Groups) }
        item { MetricCard("Pending investigations", pending.toString(), Icons.Default.Science) }
        item { Text("Ward distribution", fontWeight = FontWeight.Bold) }
        items(wards.toList()) { (ward, list) ->
            Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween) { Text(ward.ifBlank { "Unassigned" }); Text(list.size.toString(), color = Teal, fontWeight = FontWeight.Bold) }
            }
        }
        item { Text("For detailed monthly/yearly statistics and WhatsApp summaries, use the existing Google Sheets report links until the Apps Script reporting endpoint is enabled.", color = Color.Gray, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun EmptyState(text: String) { Box(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) { Text(text, color = Color.Gray) } }
