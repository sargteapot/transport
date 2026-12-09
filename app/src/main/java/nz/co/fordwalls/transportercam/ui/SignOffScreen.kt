package nz.co.fordwalls.transportercam.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import android.widget.Toast
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nz.co.fordwalls.transportercam.MainViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignOffScreen(
    jobId: String,
    isDriver: Boolean,
    viewModel: MainViewModel,
    onComplete: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val driverName by viewModel.signedInDriverName.collectAsState()
    val driverId by viewModel.driverDocumentId.collectAsState(initial = null)
    val operator = driverName.ifBlank { driverId.orEmpty() }
    var name by rememberSaveable(jobId, isDriver) { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (isDriver) "Driver Sign-off" else "Customer Sign-off") },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = !isLoading) {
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
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = if (isDriver) "Confirm vehicle pickup" else "Confirm vehicle delivery",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(Modifier.height(16.dp))

            Surface(color = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(if (isDriver) "COLLECTING DRIVER" else "DELIVERING DRIVER",
                        style = MaterialTheme.typography.labelSmall)
                    Text(operator.ifBlank { "Loading driver account..." }, style = MaterialTheme.typography.titleMedium)
                }
            }
            if (!isDriver) {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(if (isDriver) "Driver Name" else "Customer Name") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                enabled = !isLoading
                )
            }

            Spacer(Modifier.height(16.dp))

            Text("Works offline. Your signature is saved on this device and queued for FW Dispatch.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Signature",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.align(Alignment.Start)
            )
            
            SignaturePad(
                onSave = { bitmap ->
                    val signer = if (isDriver) operator else name
                    if (signer.isBlank() || operator.isBlank()) {
                        errorMessage = "Please enter name first"
                        return@SignaturePad
                    }
                    isLoading = true
                    errorMessage = null
                    viewModel.submitSignoff(jobId, isDriver, signer, bitmap) { success ->
                        isLoading = false
                        if (success) {
                            Toast.makeText(context, "Signed and saved. Syncs automatically when connected.", Toast.LENGTH_LONG).show()
                            onComplete()
                        } else {
                            errorMessage = "Could not save this sign-off. Check your job and try again; internet is not required."
                        }
                    }
                },
                onClear = { errorMessage = null },
                enabled = !isLoading && operator.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )

            if (errorMessage != null) {
                Text(
                    text = errorMessage!!,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
            
            if (isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 16.dp))
            }
        }
    }
}
