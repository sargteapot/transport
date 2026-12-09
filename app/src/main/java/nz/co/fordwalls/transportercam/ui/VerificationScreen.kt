package nz.co.fordwalls.transportercam.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.saveable.rememberSaveable
import nz.co.fordwalls.transportercam.VehicleLookup
import nz.co.fordwalls.transportercam.database.Job
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.co.fordwalls.transportercam.MainViewModel
import nz.co.fordwalls.transportercam.database.JobStatus

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VerificationScreen(
    jobId: String,
    isDelivery: Boolean = false,
    viewModel: MainViewModel,
    onVerified: (Long, String, String?) -> Unit,
    onBack: () -> Unit
) {
    val jobs by viewModel.jobs.collectAsState()
    val loading by viewModel.jobsLoading.collectAsState()
    val readError by viewModel.jobsReadError.collectAsState()
    var regoInput by rememberSaveable(jobId, isDelivery) { mutableStateOf("") }
    var chooseMatchingJob by remember { mutableStateOf(false) }
    var showScanner by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var isVerifying by remember { mutableStateOf(false) }

    val matches = VehicleLookup.matching(jobs, regoInput, jobId)
    val eligible = matches.filter { VehicleLookup.eligible(it, isDelivery) }

    fun verify(job: Job) {
        isVerifying = true
        chooseMatchingJob = false
        errorMessage = null
        viewModel.prepareVerifiedJob(job.id, regoInput, isDelivery) { folderId, error ->
            isVerifying = false
            if (folderId > 0) onVerified(folderId, job.id, null)
            else errorMessage = error ?: "Could not verify vehicle."
        }
    }

    if (showScanner) {
        OcrScanner(
            onTextScanned = { 
                regoInput = it
                errorMessage = null
                showScanner = false
            },
            onCancel = { showScanner = false }
        )
        return
    }

    if (chooseMatchingJob) {
        AlertDialog(
            onDismissRequest = { chooseMatchingJob = false },
            title = { Text("Choose the correct booking") },
            text = {
                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("More than one job matches this registration. Check the pickup and destination.")
                    eligible.forEach { job ->
                        OutlinedCard(onClick = { verify(job) }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp)) {
                                Text(job.rego + " · " + job.status.name, fontWeight = FontWeight.Bold)
                                Text(job.loadInfo)
                                Text("From: ${job.pickupAddress}", style = MaterialTheme.typography.bodySmall)
                                Text("To: ${job.deliveryAddress}", style = MaterialTheme.typography.bodySmall)
                                Text("Job: ${job.id}", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { chooseMatchingJob = false }) { Text("Cancel") } }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (isDelivery) "Verify Delivery Vehicle" else "Verify Pickup Vehicle") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = "Scan or Enter Rego/VIN",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            
            Text(
                text = if (isDelivery) "Confirm this is the vehicle being delivered" else "Searching this truck's new and accepted jobs",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp, bottom = 32.dp)
            )

            if (loading) {
                Text("Refreshing assigned jobs…", style = MaterialTheme.typography.bodySmall)
            }
            readError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

            OutlinedTextField(
                value = regoInput,
                onValueChange = { 
                    regoInput = it.uppercase()
                    chooseMatchingJob = false
                    errorMessage = null 
                },
                label = { Text("Rego/VIN") },
                modifier = Modifier.fillMaxWidth(),
                trailingIcon = {
                    IconButton(onClick = { showScanner = true }) {
                        Icon(Icons.Default.QrCodeScanner, contentDescription = "Scan")
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    autoCorrectEnabled = false
                ),
                isError = errorMessage != null
            )

            if (errorMessage != null) {
                Text(
                    text = errorMessage!!,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            Spacer(Modifier.height(32.dp))

            Button(
                onClick = {
                    if (regoInput.isBlank()) {
                        errorMessage = "Please enter or scan a Rego"
                        return@Button
                    }
                    
                    when {
                        VehicleLookup.normalize(regoInput).isEmpty() -> errorMessage = "Enter a registration or VIN."
                        eligible.size == 1 -> verify(eligible.single())
                        eligible.size > 1 -> chooseMatchingJob = true
                        loading -> errorMessage = "Assigned jobs are still loading. Try again shortly."
                        matches.any { it.status == JobStatus.PICKED_UP } && !isDelivery ->
                            errorMessage = "This vehicle is already loaded. Open its WIP job to deliver it."
                        matches.any { it.status == JobStatus.DONE } ->
                            errorMessage = "This matching job is already completed."
                        jobId.isNotBlank() -> errorMessage = "This registration does not match an eligible selected job."
                        else -> errorMessage = "No new or accepted job for this vehicle on your fleet. Check its assignment in Dispatch, or refresh assigned jobs."
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                shape = MaterialTheme.shapes.medium,
                enabled = !isVerifying
            ) {
                if (isVerifying) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                } else {
                    Text("Verify & Start Check", fontSize = 18.sp)
                }
            }
            if (errorMessage != null && jobId.isBlank()) {
                TextButton(onClick = { errorMessage = null; viewModel.refreshAssignedJobs() }, enabled = !isVerifying) {
                    Text("Refresh assigned jobs")
                }
            }
        }
    }
}
