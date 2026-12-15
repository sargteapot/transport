package nz.co.fordwalls.transportercam.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.content.Context
import android.content.Intent
import android.location.Geocoder
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.tasks.await
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import nz.co.fordwalls.transportercam.DriverRoutePlanner
import nz.co.fordwalls.transportercam.DriverRoutePlanner.Action
import nz.co.fordwalls.transportercam.DriverRoutePlanner.Point
import nz.co.fordwalls.transportercam.DriverRoutePlanner.Stop
import nz.co.fordwalls.transportercam.MainViewModel
import nz.co.fordwalls.transportercam.database.Job
import org.json.JSONArray
import java.util.Locale
import kotlin.coroutines.resume

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DriverRouteScreen(viewModel: MainViewModel, onBack: () -> Unit, onJobClick: (Job) -> Unit) {
    val company by viewModel.selectedCompanyId.collectAsState(initial = null)
    val fleet by viewModel.fleetNumber.collectAsState(initial = null)
    val driver by viewModel.driverDocumentId.collectAsState(initial = null)
    val jobs by viewModel.jobs.collectAsState()
    val signedIn by viewModel.isLoggedIn.collectAsState()
    val c = company
    val f = fleet
    val d = driver
    if (!signedIn || c.isNullOrBlank() || f.isNullOrBlank() || d.isNullOrBlank()) return
    key(c, f, d) {
        RouteContent(jobs.filter { it.companyId == c && it.fleetNumber == f },
            JSONArray(listOf(c, f, d)).toString(), onBack, onJobClick)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RouteContent(jobs: List<Job>, storageKey: String, onBack: () -> Unit, onJobClick: (Job) -> Unit) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("driver_route_order", Context.MODE_PRIVATE) }
    var saved by remember(storageKey) {
        mutableStateOf(runCatching {
            val json = JSONArray(prefs.getString(storageKey, "[]") ?: "[]")
            (0 until json.length()).map { json.getString(it) }
        }.getOrDefault(emptyList()))
    }
    val stops = remember(jobs, saved) { DriverRoutePlanner.reconcile(jobs, saved) }
    val latestStops by rememberUpdatedState(stops)
    val scope = rememberCoroutineScope()
    var start by remember { mutableStateOf("") }
    var useGps by remember { mutableStateOf(true) }
    var keepUnloadOrder by remember { mutableStateOf(true) }
    var confirmSuggestion by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    var mapStop by remember { mutableStateOf<Stop?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasRouteLocation(context)) confirmSuggestion = true
        else message = "Location permission not granted. Enable it or choose a starting address."
    }

    fun save(next: List<Stop>) {
        saved = next.map { it.key }
        prefs.edit().putString(storageKey, JSONArray(saved).toString()).apply()
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text("Route planner") }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") }
        })
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text("Your truck • your order", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("Move loads and unloads independently. Each vehicle must be loaded before it can be unloaded. Changes stay on this phone and do not change job status.", style = MaterialTheme.typography.bodySmall)
                Text("${stops.count { it.action == Action.LOAD }} to load • ${stops.count { it.action == Action.UNLOAD }} to unload",
                    style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                if (stops.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.MyLocation, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text("Start from current GPS location", modifier = Modifier.weight(1f))
                        Switch(checked = useGps, onCheckedChange = { useGps = it; message = "" }, enabled = !busy)
                    }
                    if (!useGps) OutlinedTextField(value = start, onValueChange = { start = it },
                        label = { Text("Starting address") },
                        singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = keepUnloadOrder, onCheckedChange = { keepUnloadOrder = it }, enabled = !busy)
                        Column(Modifier.weight(1f)) {
                            Text("Keep my unloading order", fontWeight = FontWeight.Medium)
                            Text("Fit collections along the way. Turn off to suggest both loading and unloading order.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            if (useGps && !hasRouteLocation(context)) permissionLauncher.launch(arrayOf(
                                Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                            else confirmSuggestion = true
                        }, enabled = !busy && (useGps || start.isNotBlank()),
                            modifier = Modifier.weight(1f)) { Text("Auto plan") }
                        OutlinedButton(onClick = { confirmReset = true }, enabled = !busy,
                            modifier = Modifier.weight(1f)) { Text("Reset order") }
                    }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Auto plan estimates straight-line distance only. Check truck access, height, weight, road limits and deck layout yourself.", style = MaterialTheme.typography.bodySmall)
                } else Text("No assigned jobs to plan.")
                if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodyMedium)
            }
            itemsIndexed(stops, key = { _, stop -> stop.key }) { index, stop ->
                val up = DriverRoutePlanner.move(stops, index, -1)
                val down = DriverRoutePlanner.move(stops, index, 1)
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("${index + 1}. ${if (stop.action == Action.LOAD) "LOAD" else "UNLOAD"} • ${stop.job.rego.ifBlank { "Vehicle" }}",
                                    fontWeight = FontWeight.Bold,
                                    color = if (stop.action == Action.LOAD) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary)
                                Text(stop.address.ifBlank { "Address unavailable" }, style = MaterialTheme.typography.bodyMedium)
                                if (stop.job.loadInfo.isNotBlank()) Text(stop.job.loadInfo, style = MaterialTheme.typography.bodySmall)
                            }
                            IconButton(onClick = { save(up); message = "" }, enabled = !busy && up != stops) { Icon(Icons.Default.KeyboardArrowUp, "Move earlier") }
                            IconButton(onClick = { save(down); message = "" }, enabled = !busy && down != stops) { Icon(Icons.Default.KeyboardArrowDown, "Move later") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { onJobClick(stop.job) }) { Text("Open job") }
                            TextButton(onClick = { mapStop = stop }, enabled = stop.address.isNotBlank()) { Text("Directions") }
                        }
                    }
                }
            }
        }
    }
    if (confirmReset) AlertDialog(onDismissRequest = { confirmReset = false }, title = { Text("Reset route order?") },
        text = { Text("Restore the default loading and unloading order. No job status will change.") },
        confirmButton = { TextButton(onClick = { save(DriverRoutePlanner.active(jobs)); confirmReset = false; message = "" }) { Text("Reset") } },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } })
    if (confirmSuggestion) AlertDialog(onDismissRequest = { confirmSuggestion = false }, title = { Text("Suggest route?") },
        text = { Text((if (useGps) "A fresh GPS position is used locally on this phone. " else "Your starting address may be sent to Android’s address lookup provider. ") +
            "Job addresses may be sent to that provider. Vehicle registrations and contact details are not sent. " +
            (if (keepUnloadOrder) "Your unloading order stays unchanged; pickups may move. " else "Loading and unloading order may change. ") +
            "No job status or route is sent to dispatch.") },
        confirmButton = { TextButton(onClick = {
            confirmSuggestion = false
            val snapshot = stops
            val originAddress = start.trim()
            val gps = useGps
            val retainUnload = keepUnloadOrder
            busy = true
            message = if (gps) "Finding current GPS position…" else "Looking up addresses…"
            scope.launch {
                try {
                    val result = withTimeout(90_000L) {
                        val origin = if (gps) currentRoutePosition(context) else routeLookup(context, originAddress)
                        if (origin == null) {
                            message = if (gps) "No recent GPS fix. Check location settings or enter a starting address. Manual order kept."
                                else "Starting address could not be located. Manual order kept."
                            return@withTimeout null
                        }
                        message = "Looking up job addresses…"
                        val points = mutableMapOf<String, Point>()
                        for (address in snapshot.map { it.address }.distinct()) {
                            val point = routeLookup(context, address) ?: return@withTimeout null
                            points[address] = point
                        }
                        DriverRoutePlanner.suggest(snapshot, origin, points, retainUnload)
                    }
                    if (latestStops != snapshot) message = "Jobs changed. Please plan again."
                    else if (result == null) {
                        if (message == "Looking up job addresses…") message = "A job address could not be located. Manual order kept."
                    }
                    else { save(result); message = "Suggested order saved. Adjust it to suit your load." }
                } catch (e: TimeoutCancellationException) {
                    message = "Address lookup timed out. Manual order kept."
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { message = "Address lookup unavailable. Manual order kept." }
                finally { busy = false }
            }
        }) { Text("Plan") } },
        dismissButton = { TextButton(onClick = { confirmSuggestion = false }) { Text("Cancel") } })
    mapStop?.let { requested ->
        AlertDialog(onDismissRequest = { mapStop = null }, title = { Text("Open directions?") },
            text = { Text("Share this stop's address with Google Maps. Check that its driving route is suitable for your truck.") },
            confirmButton = { TextButton(onClick = {
                mapStop = null
                val current = latestStops.firstOrNull { it.key == requested.key && it.address == requested.address }
                if (current != null) {
                    val url = Uri.parse("https://www.google.com/maps/dir/").buildUpon()
                        .appendQueryParameter("api", "1").appendQueryParameter("travelmode", "driving")
                        .appendQueryParameter("destination", current.address + if (current.address.contains("New Zealand", true)) "" else ", New Zealand")
                        .build()
                    try { context.startActivity(Intent(Intent.ACTION_VIEW, url)) }
                    catch (_: Exception) { Toast.makeText(context, "No maps app available", Toast.LENGTH_SHORT).show() }
                }
            }) { Text("Open") } },
            dismissButton = { TextButton(onClick = { mapStop = null }) { Text("Cancel") } })
    }
}

@Suppress("DEPRECATION")
private suspend fun routeLookup(context: Context, address: String): Point? {
    if (address.isBlank() || !Geocoder.isPresent()) return null
    val query = if (address.contains("New Zealand", true)) address else "$address, New Zealand"
    val coder = Geocoder(context, Locale.forLanguageTag("en-NZ"))
    val results = if (Build.VERSION.SDK_INT >= 33) {
        withTimeoutOrNull(8_000L) {
            suspendCancellableCoroutine<List<android.location.Address>> { continuation ->
                coder.getFromLocationName(query, 1, object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<android.location.Address>) {
                        if (continuation.isActive) continuation.resume(addresses)
                    }
                    override fun onError(errorMessage: String?) {
                        if (continuation.isActive) continuation.resume(emptyList())
                    }
                })
            }
        }
    } else withContext(Dispatchers.IO) { coder.getFromLocationName(query, 1) }
    val a = results?.firstOrNull() ?: return null
    if (!a.hasLatitude() || !a.hasLongitude() || !a.countryCode.equals("NZ", true)) return null
    return Point(a.latitude, a.longitude)
}

private fun hasRouteLocation(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

@SuppressLint("MissingPermission")
private suspend fun currentRoutePosition(context: Context): Point? {
    if (!hasRouteLocation(context)) return null
    val precise = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val cancellation = CancellationTokenSource()
    val request = CurrentLocationRequest.Builder()
        .setPriority(if (precise) Priority.PRIORITY_HIGH_ACCURACY else Priority.PRIORITY_BALANCED_POWER_ACCURACY)
        .setMaxUpdateAgeMillis(10_000L)
        .setDurationMillis(15_000L)
        .build()
    return try {
        val location = withTimeoutOrNull(18_000L) {
            LocationServices.getFusedLocationProviderClient(context)
                .getCurrentLocation(request, cancellation.token).await()
        } ?: return null
        val age = SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos
        if (age !in 0L..30_000_000_000L || !hasRouteLocation(context)) null
        else Point(location.latitude, location.longitude)
    } finally {
        cancellation.cancel()
    }
}
