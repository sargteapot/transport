package nz.co.fordwalls.transportercam.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.res.painterResource
import nz.co.fordwalls.transportercam.R
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Assignment
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import nz.co.fordwalls.transportercam.MainViewModel
import nz.co.fordwalls.transportercam.database.Job
import nz.co.fordwalls.transportercam.database.JobStatus
import nz.co.fordwalls.transportercam.database.MediaAsset
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    viewModel: MainViewModel,
    initialTab: Int = 0,
    onTabSelected: (Int) -> Unit,
    onJobClick: (Job) -> Unit,
    onRouteClick: () -> Unit,
    onScanClick: () -> Unit,
    onWharfScanClick: () -> Unit,
    onPrestartClick: () -> Unit,
    onPhotosClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onLogout: () -> Unit
) {
    val jobs by viewModel.jobs.collectAsState()
    val pending by viewModel.pendingSyncCount.collectAsState(initial = 0)
    val driverName by viewModel.signedInDriverName.collectAsState()
    val driverId by viewModel.driverDocumentId.collectAsState(initial = null)
    val operator = driverName.ifBlank { driverId.orEmpty() }
    var showHandover by remember { mutableStateOf(false) }
    val fleetNumber by viewModel.fleetNumber.collectAsState(initial = "...")
    val tabs = listOf("Today", "New", "WIP", "Done")
    var showClearDoneConfirmation by remember { mutableStateOf(false) }
    var clearDoneError by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { 
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Image(painterResource(R.drawable.custom_app_logo), contentDescription = null, modifier = Modifier.size(40.dp))
                        Column {
                            Text("FW Driver", style = MaterialTheme.typography.titleLarge)
                            Text("FLEET $fleetNumber", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                            Text(operator, style = MaterialTheme.typography.bodySmall, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onSettingsClick) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                    IconButton(onClick = { showHandover = true }) {
                        Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = "Switch driver or sign out")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            HorizontalDivider(color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.55f))
            if (pending > 0) {
                Surface(color = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("$pending saved change${if (pending == 1) "" else "s"} waiting to sync",
                            style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = viewModel::syncNow) { Text("Retry", color = MaterialTheme.colorScheme.onTertiaryContainer) }
                    }
                }
            }
            Surface(color = MaterialTheme.colorScheme.surface) {
                TabRow(
                    selectedTabIndex = initialTab,
                    containerColor = MaterialTheme.colorScheme.surface,
                    divider = {},
                    indicator = { positions ->
                        TabRowDefaults.SecondaryIndicator(
                            modifier = with(TabRowDefaults) { Modifier.tabIndicatorOffset(positions[initialTab]) },
                            color = MaterialTheme.colorScheme.tertiary)
                    }
                ) {
                    tabs.forEachIndexed { index, title ->
                        Tab(
                            selected = initialTab == index,
                            onClick = { onTabSelected(index) },
                            text = { Text(title, fontWeight = if (initialTab == index) FontWeight.Bold else FontWeight.Medium) }
                        )
                    }
                }
            }

            when (initialTab) {
                0 -> TodayTab(onScanClick, onWharfScanClick, onPrestartClick, onPhotosClick, onRouteClick)
                else -> {
                    val filteredJobs = remember(jobs, initialTab) {
                        when (initialTab) {
                            1 -> jobs.filter { it.status == JobStatus.NEW }
                            2 -> jobs.filter { it.status == JobStatus.ACCEPTED || it.status == JobStatus.PICKED_UP }
                            else -> jobs.filter { it.status == JobStatus.DONE }
                        }
                    }

                    if (filteredJobs.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "No jobs found in ${tabs[initialTab]}",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (initialTab == 3) {
                                item {
                                    OutlinedButton(
                                        onClick = { showClearDoneConfirmation = true },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Default.ClearAll, contentDescription = null)
                                        Spacer(Modifier.width(8.dp))
                                        Text("Clear completed jobs")
                                    }
                                }
                            }
                            items(filteredJobs) { job ->
                                JobCard(
                                    job = job,
                                    onClick = { onJobClick(job) },
                                    onAccept = if (initialTab == 1) {
                                        { viewModel.updateJobStatus(job.id, JobStatus.ACCEPTED) }
                                    } else null
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showHandover) {
        AlertDialog(
            onDismissRequest = { showHandover = false },
            title = { Text("Driver handover") },
            text = {
                Text(if (pending > 0)
                    "Saved changes are still waiting to sync. Sync before switching drivers on this phone. If you sign out anyway, your pending signatures require your account to upload later. Another driver can sign in on their own phone using the same fleet."
                    else "Switch drivers on this phone, or sign in on another phone with the same fleet. Jobs stay with the truck and your completed signatures remain yours.")
            },
            confirmButton = {
                if (pending > 0) {
                    TextButton(onClick = { viewModel.syncNow(); showHandover = false }) { Text("Sync now") }
                } else {
                    Button(onClick = { showHandover = false; onLogout() }) { Text("Switch / sign out") }
                }
            },
            dismissButton = {
                Row {
                    if (pending > 0) TextButton(onClick = { showHandover = false; onLogout() }) {
                        Text("Sign out anyway")
                    }
                    TextButton(onClick = { showHandover = false }) { Text("Cancel") }
                }
            }
        )
    }

    if (showClearDoneConfirmation) {
        AlertDialog(
            onDismissRequest = { showClearDoneConfirmation = false },
            title = { Text("Clear completed jobs?") },
            text = { Text("This removes all completed jobs from this truck's Done tab.") },
            confirmButton = {
                Button(onClick = {
                    showClearDoneConfirmation = false
                    viewModel.clearDoneJobs { success -> clearDoneError = !success }
                }) {
                    Text("Clear")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDoneConfirmation = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (clearDoneError) {
        AlertDialog(
            onDismissRequest = { clearDoneError = false },
            title = { Text("Could not clear jobs") },
            text = { Text("Please check the connection and try again.") },
            confirmButton = {
                TextButton(onClick = { clearDoneError = false }) { Text("OK") }
            }
        )
    }
}

@Composable
fun TodayTab(onScan: () -> Unit, onWharfScan: () -> Unit, onPrestart: () -> Unit, onPhotosClick: () -> Unit, onRoute: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
            Text("Driver tools", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.tertiary)
            Text("Everything needed for today's work", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        DashboardButton(
            text = "Route planner",
            supportingText = "Choose your loading and unloading order",
            icon = Icons.Default.Route,
            onClick = onRoute
        )
        DashboardButton(
            text = "Scan Booked Vehicle",
            supportingText = "Match a vehicle to an assigned job",
            icon = Icons.Default.QrCodeScanner,
            onClick = onScan
        )
        DashboardButton(
            text = "Wharf Scan (Global)",
            supportingText = "Record a vehicle arriving at the wharf",
            icon = Icons.Default.Anchor,
            onClick = onWharfScan
        )
        DashboardButton(
            text = "Pre-start Checklist",
            supportingText = "Complete the daily vehicle inspection",
            icon = Icons.AutoMirrored.Filled.Assignment,
            onClick = onPrestart
        )
        DashboardButton(
            text = "Photos",
            supportingText = "Review photos saved on this device",
            icon = Icons.Default.PhotoLibrary,
            onClick = onPhotosClick
        )
        
        Spacer(Modifier.height(8.dp))
        
        Text(
            "Welcome back! Please complete your pre-start before departing.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 16.dp)
        )
    }
}

@Composable
fun DashboardButton(text: String, supportingText: String, icon: ImageVector, onClick: () -> Unit) {
    OutlinedCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start
        ) {
            Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.primaryContainer) {
                Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(12.dp).size(26.dp))
            }
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(supportingText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun JobCard(job: Job, onClick: () -> Unit, onAccept: (() -> Unit)? = null) {
    val dateFormat = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
    val activeContact = if (job.status == JobStatus.PICKED_UP) job.deliveryContact else job.pickupContact
    val contactLabel = if (job.status == JobStatus.PICKED_UP) "Delivery Contact" else "Pickup Contact"

    OutlinedCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.outlinedCardColors(
            containerColor = when (job.status) {
                JobStatus.NEW -> MaterialTheme.colorScheme.surface
                JobStatus.PICKED_UP -> MaterialTheme.colorScheme.secondaryContainer
                else -> MaterialTheme.colorScheme.surface
            }
        )
    ) {
        SelectionContainer {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Rego: ${job.rego}",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    StatusBadge(status = job.status)
                }
                
                Spacer(Modifier.height(8.dp))
                
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Phone,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(contactLabel, style = MaterialTheme.typography.labelSmall)
                            Text(
                                text = activeContact.ifBlank { "No Contact Info" },
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.ExtraBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                
                DetailRow(icon = Icons.Default.Inventory, text = job.loadInfo)
                DetailRow(icon = Icons.Default.ArrowUpward, text = "From: ${job.pickupAddress}")
                DetailRow(icon = Icons.Default.ArrowDownward, text = "To: ${job.deliveryAddress}")
                
                Spacer(Modifier.height(8.dp))
                
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        text = "Received: ${dateFormat.format(Date(job.createdAt))}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    job.dispatchedBy?.let {
                        Text(
                            text = "By: $it",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                if (onAccept != null) {
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = onAccept,
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Accept Job", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun StatusBadge(status: JobStatus) {
    val dark = MaterialTheme.colorScheme.background.red < 0.5f
    val color = when (status) {
        JobStatus.NEW -> MaterialTheme.colorScheme.primary
        JobStatus.ACCEPTED -> if (dark) Color(0xFFFFC17C) else Color(0xFF8A4600)
        JobStatus.PICKED_UP -> if (dark) Color(0xFF9CE0B5) else Color(0xFF21643D)
        JobStatus.DONE -> MaterialTheme.colorScheme.onSurfaceVariant
        JobStatus.ONSCAN -> if (dark) Color(0xFFD8B8FF) else Color(0xFF613A9B)
    }
    
    Surface(
        color = color.copy(alpha = 0.1f),
        contentColor = color,
        shape = MaterialTheme.shapes.extraLarge
    ) {
        Text(
            text = status.name,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
fun DetailRow(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.width(8.dp))
        Text(text = text, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
    }
}
