package nz.co.fordwalls.transportercam

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.media.RingtoneManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import android.util.AtomicFile
import kotlinx.coroutines.CancellationException
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.StorageMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job as CoroutineJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import nz.co.fordwalls.transportercam.database.*
import nz.co.fordwalls.transportercam.ui.ChecklistItem
import nz.co.fordwalls.transportercam.ui.PrestartItem
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import org.json.JSONArray
import org.json.JSONObject

private data class StoredSession(
    val companyId: String?,
    val driverId: String?,
    val fleetNumber: String?,
    val startedAt: Long?,
    val firebaseAuthenticated: Boolean
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val appUpdater = AppUpdater(application, viewModelScope)
    val updateState: StateFlow<UpdateState> = appUpdater.state
    private val database = AppDatabase.getDatabase(application)
    private val dao: TransporterDao = database.transporterDao()
    private val settingsDataStore = SettingsDataStore(application)
    
    private val firestoreResult = runCatching {
        FirebaseFirestore.getInstance(FirebaseApp.getInstance(), "transport")
    }
    private val firestore: FirebaseFirestore get() = firestoreResult.getOrThrow()
    private val paths by lazy { TenantFirestorePaths(firestore) }
    private val auth: FirebaseAuth = FirebaseAuth.getInstance()
    private val functions: FirebaseFunctions = FirebaseFunctions.getInstance("us-east1")
    private val firebaseAuthenticated = MutableStateFlow(auth.currentUser != null)
    private val _signedInDriverName = MutableStateFlow(auth.currentUser?.displayName.orEmpty())
    val signedInDriverName: StateFlow<String> = _signedInDriverName
    private val authStateListener = FirebaseAuth.AuthStateListener { firebaseAuth ->
        _signedInDriverName.value = firebaseAuth.currentUser?.displayName.orEmpty()
        firebaseAuthenticated.value = firebaseAuth.currentUser != null
    }
    private val storageResult = runCatching { FirebaseStorage.getInstance(FirebaseApp.getInstance()) }
    private val storage: FirebaseStorage get() = storageResult.getOrThrow()
    
    val fleetNumber: Flow<String?> = settingsDataStore.fleetNumber
    val selectedCompanyId: Flow<String?> = settingsDataStore.selectedCompanyId
    val selectedCompanyName: Flow<String?> = settingsDataStore.selectedCompanyName
    val driverDocumentId: Flow<String?> = settingsDataStore.driverDocumentId
    val sessionStartedAt: Flow<Long?> = settingsDataStore.sessionStartedAt
    private val _isLoggedIn = MutableStateFlow(false)
    val isLoggedIn: StateFlow<Boolean> = _isLoggedIn
    private val _companies = MutableStateFlow<List<CompanySummary>>(emptyList())
    val companies: StateFlow<List<CompanySummary>> = _companies
    private val _companiesLoading = MutableStateFlow(true)
    val companiesLoading: StateFlow<Boolean> = _companiesLoading
    private val _companyLoadError = MutableStateFlow<String?>(null)
    val companyLoadError: StateFlow<String?> = _companyLoadError
    private val _companyListOffline = MutableStateFlow(false)
    val companyListOffline: StateFlow<Boolean> = _companyListOffline
    private val _activeCompanyId = MutableStateFlow<String?>(null)
    private val _prestartRequired = MutableStateFlow<Boolean?>(null)
    val prestartRequired: StateFlow<Boolean?> = _prestartRequired
    private val _prestartCheckError = MutableStateFlow<String?>(null)
    val prestartCheckError: StateFlow<String?> = _prestartCheckError

    private var jobsListener: ListenerRegistration? = null
    private val _jobs = MutableStateFlow<List<Job>>(emptyList())
    val jobs: StateFlow<List<Job>> = _jobs
    private val _jobsLoading = MutableStateFlow(true)
    val jobsLoading: StateFlow<Boolean> = _jobsLoading
    private val _jobsReadError = MutableStateFlow<String?>(null)
    val jobsReadError: StateFlow<String?> = _jobsReadError

    fun refreshAssignedJobs() {
        viewModelScope.launch {
            val company = _activeCompanyId.value ?: return@launch
            val fleet = settingsDataStore.fleetNumber.firstOrNull() ?: return@launch
            if (_isLoggedIn.value) startJobsListener(company, fleet)
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val allFolders: Flow<List<Folder>> = selectedCompanyId.flatMapLatest { companyId ->
        if (companyId == null) kotlinx.coroutines.flow.flowOf(emptyList()) else dao.getAllFolders(companyId)
    }
    
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val foldersWithTimestamps: Flow<List<FolderWithTimestamps>> = allFolders.flatMapLatest { folders ->
        if (folders.isEmpty()) return@flatMapLatest kotlinx.coroutines.flow.flowOf(emptyList())
        
        val flows = folders.map { folder ->
            dao.getMediaForFolder(folder.companyId, folder.id).map { media ->
                FolderWithTimestamps(
                    folder = folder,
                    earliestMedia = media.minByOrNull { it.timestamp }?.timestamp,
                    latestMedia = media.maxByOrNull { it.timestamp }?.timestamp
                )
            }
        }
        combine(flows) { it.toList() }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val allMediaAssets: Flow<List<MediaAsset>> = selectedCompanyId.flatMapLatest { companyId ->
        if (companyId == null) kotlinx.coroutines.flow.flowOf(emptyList()) else dao.getAllMediaAssets(companyId)
    }

    val notificationsEnabled: Flow<Boolean> = settingsDataStore.notificationsEnabled
    val timestampEnabled: Flow<Boolean> = settingsDataStore.timestampEnabled
    val dateFormat: Flow<String> = settingsDataStore.dateFormat
    val gpsEnabled: Flow<Boolean> = settingsDataStore.gpsEnabled
    val darkMode: Flow<String> = settingsDataStore.darkMode
    val imageQuality: Flow<Int> = settingsDataStore.imageQuality
    val shareSummaryEnabled: Flow<Boolean> = settingsDataStore.shareSummaryEnabled
    val captureFeedbackEnabled: Flow<Boolean> = settingsDataStore.captureFeedbackEnabled
    val pendingSyncCount: Flow<Int> = combine(
        dao.observePendingSyncCount(), dao.observePendingMediaCount()
    ) { changes, media -> changes + media }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val syncQueueEntries: Flow<List<SyncQueueEntry>> = combine(selectedCompanyId, fleetNumber) { c, f -> c to f }
        .flatMapLatest { (company, fleet) ->
            if (company.isNullOrBlank() || fleet.isNullOrBlank()) kotlinx.coroutines.flow.flowOf(emptyList())
            else combine(dao.observeCompanyPendingSync(company), dao.observeFleetPendingMedia(company, fleet), jobs) { changes, media, currentJobs ->
                val fleetJobs = currentJobs.filter { it.companyId == company && it.fleetNumber == fleet }.associateBy { it.id }
                val entries = changes.mapNotNull { item ->
                    val payload = runCatching { JSONObject(item.payload) }.getOrNull()
                    val job = fleetJobs[item.targetId]
                    if (job == null && !(item.type == "PRESTART" && payload?.optString("fleet") == fleet)) return@mapNotNull null
                    val action = when (item.type) {
                        "SIGNATURE" -> if (payload?.optString("evidenceId") == "driver-signature") "Pickup signature" else "Delivery signature"
                        "JOB_STATUS" -> "Job status"
                        "CHECKLIST" -> "Vehicle checklist"
                        "PRESTART" -> "Daily pre-start"
                        "CLEAR_JOB" -> "Clear completed job"
                        "DRIVER_NOTE" -> "Driver note"
                        else -> "Queued change"
                    }
                    SyncQueueEntry(listOfNotNull(job?.rego, action).joinToString(" · "),
                        item.lastError?.let { "$it (attempts: ${item.attempts})" } ?: "Saved locally; waiting for sync",
                        item.lastError != null)
                }
                entries + media.map { asset ->
                    val job = fleetJobs[asset.jobId]
                    SyncQueueEntry(listOfNotNull(job?.rego, if (asset.isVideo) "Video" else "Photo").joinToString(" · "),
                        asset.cloudError ?: "Saved locally; waiting for upload", asset.cloudState == "FAILED")
                }
            }
        }

    private var isFirstSync = true
    private val NOTIFICATION_CHANNEL_ID = "new_jobs_channel"
    
    // Batching logic
    private var pendingNotificationCount = 0
    private var notificationJob: CoroutineJob? = null
    private var sessionExpiryJob: CoroutineJob? = null
    private var unauthenticatedSessionCleanupJob: CoroutineJob? = null
    private var activeSessionKey: String? = null

    private suspend fun queueSync(companyId: String, type: String, targetId: String, payload: JSONObject) {
        dao.insertPendingSync(PendingSync(companyId = companyId, type = type, targetId = targetId, payload = payload.toString()))
        OfflineSync.schedule(getApplication())
    }

    init {
        createNotificationChannel()
        // Re-arm any work left behind by a process kill or device restart.
        OfflineSync.schedule(application)
        appUpdater.check()
        auth.addAuthStateListener(authStateListener)
        if (firestoreResult.isFailure) {
            _companiesLoading.value = false
            _companyLoadError.value = "Cannot connect to the required Firestore database 'transport'."
            if (BuildConfig.DEBUG) Log.e("FleetDebug", "Named Firestore database initialization failed", firestoreResult.exceptionOrNull())
        } else {
            val settings = FirebaseFirestoreSettings.Builder()
                .setPersistenceEnabled(true)
                .build()
            firestore.firestoreSettings = settings

            viewModelScope.launch { settingsDataStore.migrateExistingSessionToFordWalls() }
            viewModelScope.launch {
                combine(selectedCompanyId, driverDocumentId, fleetNumber, sessionStartedAt, firebaseAuthenticated) { company, driver, fleet, startedAt, authenticated ->
                    StoredSession(company, driver, fleet, startedAt, authenticated)
                }.collect { session ->
                    val company = session.companyId
                    val driver = session.driverId
                    val fleet = session.fleetNumber
                    val startedAt = session.startedAt
                    _activeCompanyId.value = company
                    val complete = !company.isNullOrBlank() && !driver.isNullOrBlank() && !fleet.isNullOrBlank() && startedAt != null
                    val valid = complete && session.firebaseAuthenticated && !SessionPolicy.isExpired(startedAt!!)
                    _isLoggedIn.value = valid
                    if (valid) {
                        unauthenticatedSessionCleanupJob?.cancel()
                        val sessionKey = "$company::$driver::$fleet::$startedAt"
                        if (activeSessionKey != sessionKey) {
                            activeSessionKey = sessionKey
                            OfflineSync.schedule(application)
                            startJobsListener(company!!, fleet!!)
                            scheduleSessionExpiry(sessionKey, startedAt!!)
                            checkDailyPrestart(company, fleet)
                        }
                    } else {
                        if (complete && SessionPolicy.isExpired(startedAt!!)) {
                            settingsDataStore.clearDriverSession()
                        } else if (complete && !session.firebaseAuthenticated) {
                            unauthenticatedSessionCleanupJob?.cancel()
                            unauthenticatedSessionCleanupJob = viewModelScope.launch {
                                delay(1500)
                                if (auth.currentUser == null) settingsDataStore.clearDriverSession()
                            }
                        }
                        activeSessionKey = null
                        sessionExpiryJob?.cancel()
                        stopJobsListener()
                        _jobs.value = emptyList()
                        _prestartRequired.value = null
                    }
                }
            }
            loadCompanies()
        }
    }

    private fun scheduleSessionExpiry(sessionKey: String, startedAt: Long) {
        sessionExpiryJob?.cancel()
        sessionExpiryJob = viewModelScope.launch {
            delay(SessionPolicy.remainingMillis(startedAt))
            if (activeSessionKey == sessionKey) logout()
        }
    }

    private fun checkDailyPrestart(companyId: String, fleet: String) {
        val sessionKey = activeSessionKey
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
        _prestartRequired.value = null
        _prestartCheckError.value = null
        viewModelScope.launch {
            val localComplete = settingsDataStore.completedPrestartDate(companyId, fleet) == today ||
                dao.getPendingPrestarts(companyId, "$today%").any {
                    runCatching { JSONObject(it.payload).getString("fleet") == fleet }.getOrDefault(false)
                }
            if (activeSessionKey != sessionKey) return@launch
            if (localComplete) {
                _prestartRequired.value = false
                return@launch
            }
            paths.prestarts(companyId, fleet).whereEqualTo("date", today).limit(1).get()
                .addOnSuccessListener { snapshot ->
                    if (activeSessionKey != sessionKey) return@addOnSuccessListener
                    _prestartRequired.value = snapshot.isEmpty
                    if (!snapshot.isEmpty) viewModelScope.launch {
                        settingsDataStore.rememberCompletedPrestart(companyId, fleet, today)
                    }
                }
                .addOnFailureListener { error ->
                    if (activeSessionKey != sessionKey) return@addOnFailureListener
                    _prestartCheckError.value = "Could not verify today's pre-start: ${error.localizedMessage}"
                    _prestartRequired.value = true
                }
        }
    }

    fun loadCompanies() {
        if (firestoreResult.isFailure) {
            _companiesLoading.value = false
            _companyLoadError.value = "Cannot connect to the required Firestore database 'transport'."
            return
        }
        _companiesLoading.value = true
        _companyLoadError.value = null
        paths.companies().whereEqualTo("active", true).get()
            .addOnSuccessListener { snapshot ->
                _companies.value = snapshot.documents.mapNotNull { doc ->
                    val name = doc.getString("name") ?: return@mapNotNull null
                    CompanySummary(doc.id.lowercase(), name, doc.getString("shortName"), doc.getString("accentColor"))
                }.sortedBy { it.name }
                _companyListOffline.value = snapshot.metadata.isFromCache
                _companiesLoading.value = false
                if (_companies.value.isEmpty()) {
                    _companyLoadError.value = "No active companies are configured in the company directory."
                }
                if (BuildConfig.DEBUG) Log.d("FleetDebug", "Company directory returned ${_companies.value.size} active companies; cache=${snapshot.metadata.isFromCache}")
            }
            .addOnFailureListener { error ->
                _companiesLoading.value = false
                _companyListOffline.value = _companies.value.isNotEmpty()
                _companyLoadError.value = if (_companies.value.isEmpty())
                    "Unable to load companies: ${error.localizedMessage}" else null
                if (BuildConfig.DEBUG) Log.e("FleetDebug", "Company directory read failed", error)
            }
    }

    fun selectCompany(company: CompanySummary) {
        viewModelScope.launch { settingsDataStore.selectCompany(company) }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val name = "Job Notifications"
            val descriptionText = "Alerts for new assigned jobs"
            val importance = NotificationManager.IMPORTANCE_HIGH
            val channel = NotificationChannel(NOTIFICATION_CHANNEL_ID, name, importance).apply {
                description = descriptionText
                enableVibration(true)
                setShowBadge(true)
            }
            val notificationManager: NotificationManager =
                getApplication<Application>().getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun startJobsListener(companyId: String, fleetNumber: String) {
        stopJobsListener()
        if (BuildConfig.DEBUG) Log.d("FleetDebug", "Starting jobs listener for fleet: $fleetNumber")
        
        isFirstSync = true
        _jobsLoading.value = true
        _jobsReadError.value = null
        val listenerSession = activeSessionKey
        // An orderBy excludes otherwise valid jobs whose createdAt field is absent.
        // Read only this fleet and sort locally instead.
        jobsListener = paths.jobs(companyId)
            .whereEqualTo("fleetNumber", fleetNumber)
            .addSnapshotListener { snapshot, error ->
                if (_activeCompanyId.value != companyId || activeSessionKey != listenerSession) return@addSnapshotListener
                if (error != null) {
                    _jobsLoading.value = false
                    _jobsReadError.value = "Could not refresh assigned jobs. Try again when connected."
                    if (BuildConfig.DEBUG) Log.e("FleetDebug", "Firestore Error: ${error.message}", error)
                    return@addSnapshotListener
                }
                
                if (!isFirstSync) {
                    val newJobsInBatch = snapshot?.documentChanges?.count { it.type == DocumentChange.Type.ADDED } ?: 0
                    if (newJobsInBatch > 0) {
                        if (BuildConfig.DEBUG) Log.d("FleetDebug", "$newJobsInBatch new jobs detected in snapshot. Batching...")
                        triggerBatchedNotification(newJobsInBatch)
                    }
                }
                isFirstSync = false
                
                val jobList = mutableListOf<Job>()
                val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }

                snapshot?.documents?.forEach { doc ->
                    try {
                        val data = doc.data ?: return@forEach

                        val clearedFromFleets = data["clearedFromFleets"] as? List<*>
                        if (clearedFromFleets?.any { it?.toString() == fleetNumber } == true) {
                            return@forEach
                        }
                        
                        val createdAtRaw = data["createdAt"]
                        val createdAtMs = when (createdAtRaw) {
                            is Number -> createdAtRaw.toLong()
                            is String -> try { isoFormat.parse(createdAtRaw)?.time ?: System.currentTimeMillis() } catch(e: Exception) { System.currentTimeMillis() }
                            else -> System.currentTimeMillis()
                        }

                        val status = runCatching {
                            JobStatus.valueOf(data["status"]?.toString()?.trim()?.uppercase(java.util.Locale.ROOT) ?: "NEW")
                        }.getOrNull() ?: return@forEach
                        val job = Job(
                            companyId = companyId,
                            id = doc.id,
                            fleetNumber = data["fleetNumber"]?.toString() ?: "",
                            rego = data["rego"]?.toString() ?: "UNKNOWN",
                            loadInfo = data["loadInfo"]?.toString() ?: "",
                            pickupAddress = data["pickupAddress"]?.toString() ?: "",
                            deliveryAddress = data["deliveryAddress"]?.toString() ?: "",
                            pickupContact = data["pickupContact"]?.toString() ?: data["contactInfo"]?.toString() ?: "",
                            deliveryContact = data["deliveryContact"]?.toString() ?: "",
                            notes = data["notes"]?.toString(),
                            status = status,
                            driverName = data["driverName"]?.toString(),
                            driverSignatureUrl = data["driverSignaturePath"]?.toString() ?: data["driverSignatureUrl"]?.toString(),
                            customerName = data["customerName"]?.toString(),
                            customerSignatureUrl = data["customerSignaturePath"]?.toString() ?: data["customerSignatureUrl"]?.toString(),
                            pickupChecklistJson = data["pickupChecklistJson"]?.toString(),
                            dropoffChecklistJson = data["dropoffChecklistJson"]?.toString(),
                            createdAt = createdAtMs,
                            dispatchedBy = data["dispatchedBy"]?.toString(),
                            photoUrls = data["photoUrls"]?.toString()
                        )
                        jobList.add(job)
                    } catch (e: Exception) {
                        if (BuildConfig.DEBUG) Log.e("FleetDebug", "Failed to parse job document ${doc.id}: ${e.message}")
                    }
                }
                
                viewModelScope.launch {
                    try {
                        val mergedJobs = database.withTransaction {
                            val pendingIds = dao.getPendingJobIds(companyId).toSet()
                            jobList.map { remote ->
                                if (remote.id in pendingIds) dao.getJobById(companyId, remote.id) ?: remote else remote
                            }.also { merged -> merged.forEach { dao.insertJob(it) } }
                        }
                        if (_activeCompanyId.value == companyId && activeSessionKey == listenerSession) {
                            _jobs.value = mergedJobs.sortedByDescending { it.createdAt }
                            _jobsLoading.value = false
                            _jobsReadError.value = null
                        }
                    } catch (e: Exception) {
                        if (activeSessionKey == listenerSession) {
                            _jobsLoading.value = false
                            _jobsReadError.value = "Could not load the assigned job list."
                        }
                        if (BuildConfig.DEBUG) Log.e("FleetDebug", "Failed to sync jobs to local DB: ${e.message}")
                    }
                }
            }
    }

    private fun triggerBatchedNotification(count: Int) {
        pendingNotificationCount += count
        
        // Cancel previous timer if it's still waiting
        notificationJob?.cancel()
        
        // Start a new timer
        notificationJob = viewModelScope.launch {
            delay(3000) // Wait 3 seconds for more jobs to arrive
            
            val enabled = settingsDataStore.notificationsEnabled.map { it }.firstOrNull() ?: true
            if (enabled) {
                showJobNotification(pendingNotificationCount)
            }
            
            // Reset for next batch
            pendingNotificationCount = 0
        }
    }

    private fun showJobNotification(count: Int) {
        val context = getApplication<Application>()
        if (BuildConfig.DEBUG) Log.d("FleetDebug", "Posting batched notification for $count jobs")
        
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            putExtra("companyId", _activeCompanyId.value)
        }
        val pendingIntent: PendingIntent = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)

        val title = if (count == 1) "New Job Received" else "New Jobs Received"
        val message = if (count == 1) "A new job has been dispatched to your truck." else "$count new jobs have been dispatched to your truck."

        val defaultSoundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

        val builder = NotificationCompat.Builder(context, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(message)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setSound(defaultSoundUri)
            .setVibrate(longArrayOf(500, 500, 500))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        val notificationManager: NotificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        
        try {
            // Use fixed ID to replace previous notification in this batch
            notificationManager.notify(1001, builder.build())
        } catch (e: Exception) {
            if (BuildConfig.DEBUG) Log.e("FleetDebug", "Failed to post notification", e)
        }
    }

    private fun stopJobsListener() {
        jobsListener?.remove()
        jobsListener = null
        notificationJob?.cancel()
        notificationJob = null
        pendingNotificationCount = 0
    }

    fun unifiedLogin(companyId: String, username: String, pass: String, fleet: String, onResult: (Boolean, String?) -> Unit) {
        val upperFleet = fleet.trim().uppercase()
        val user = username.trim().lowercase()
        
        if (BuildConfig.DEBUG) Log.d("FleetDebug", "Attempting driver login")
        
        if (_activeCompanyId.value != companyId) {
            onResult(false, "Company selection changed. Please try again.")
            return
        }
        functions.getHttpsCallable("driverLogin")
            .call(mapOf("companyId" to companyId, "username" to user, "password" to pass, "fleetNumber" to upperFleet))
            .addOnSuccessListener { callableResult ->
                @Suppress("UNCHECKED_CAST")
                val result = callableResult.data as? Map<String, Any?>
                val customToken = result?.get("token")?.toString().orEmpty()
                val driverDocId = result?.get("driverId")?.toString().orEmpty()
                val returnedCompany = result?.get("companyId")?.toString().orEmpty()
                val returnedFleet = result?.get("fleetNumber")?.toString().orEmpty()
                if (customToken.isBlank() || driverDocId.isBlank() || returnedCompany != companyId || returnedFleet != upperFleet) {
                    onResult(false, "The secure login response was incomplete. Please retry.")
                    return@addOnSuccessListener
                }
                auth.signInWithCustomToken(customToken)
                    .addOnSuccessListener {
                        viewModelScope.launch {
                            if (_activeCompanyId.value != companyId) {
                                auth.signOut()
                                withContext(Dispatchers.Main) { onResult(false, "Company selection changed. Please try again.") }
                                return@launch
                            }
                            _signedInDriverName.value = auth.currentUser?.displayName?.takeIf { it.isNotBlank() } ?: user
                            settingsDataStore.commitDriverSession(driverDocId, upperFleet)
                            withContext(Dispatchers.Main) { onResult(true, null) }
                        }
                    }
                    .addOnFailureListener { error ->
                        onResult(false, "Secure sign-in failed: ${error.localizedMessage ?: "Please retry."}")
                    }
            }
            .addOnFailureListener { error ->
                val functionsError = error as? FirebaseFunctionsException
                val message = when (functionsError?.code) {
                    FirebaseFunctionsException.Code.UNAUTHENTICATED -> "The company, username, password, or fleet is incorrect."
                    FirebaseFunctionsException.Code.RESOURCE_EXHAUSTED -> "Too many attempts. Wait 15 minutes and retry."
                    FirebaseFunctionsException.Code.FAILED_PRECONDITION -> functionsError.message
                        ?: "This driver login must be secured by the Site Owner first."
                    FirebaseFunctionsException.Code.NOT_FOUND -> "The secure login service has not been deployed yet."
                    FirebaseFunctionsException.Code.UNAVAILABLE,
                    FirebaseFunctionsException.Code.DEADLINE_EXCEEDED -> "The secure login service could not be reached. Retry when signal returns."
                    else -> functionsError?.message ?: error.localizedMessage ?: "Secure login failed."
                }
                onResult(false, message)
            }
    }

    fun logout() {
        activeSessionKey = null
        sessionExpiryJob?.cancel()
        sessionExpiryJob = null
        unauthenticatedSessionCleanupJob?.cancel()
        stopJobsListener()
        _jobs.value = emptyList()
        auth.signOut()
        viewModelScope.launch {
            settingsDataStore.clearDriverSession()
        }
    }

    fun changeCompany() {
        activeSessionKey = null
        sessionExpiryJob?.cancel()
        sessionExpiryJob = null
        unauthenticatedSessionCleanupJob?.cancel()
        stopJobsListener()
        _jobs.value = emptyList()
        auth.signOut()
        viewModelScope.launch { settingsDataStore.clearCompanyAndDriverSession() }
    }

    override fun onCleared() {
        unauthenticatedSessionCleanupJob?.cancel()
        auth.removeAuthStateListener(authStateListener)
        super.onCleared()
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsDataStore.setNotificationsEnabled(enabled)
        }
    }

    // Read only the delivery evidence for the selected, assigned job. Local pending
    // evidence supplies the operator while offline, before Firestore has the record.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observeDeliveryOperator(jobId: String, signaturePath: String): Flow<String?> {
        val company = _activeCompanyId.value ?: return kotlinx.coroutines.flow.flowOf(null)
        val remote = callbackFlow<String?> {
            trySend(null)
            val registration = paths.evidence(company, jobId).document("customer-signature")
                .addSnapshotListener { snapshot, _ ->
                    val name = if (snapshot?.getString("storagePath") == signaturePath &&
                        snapshot.getString("status") == "ready") {
                        snapshot.getString("driverName") ?: snapshot.getString("driverId")
                    } else null
                    trySend(name)
                }
            awaitClose { registration.remove() }
        }
        return combine(dao.observePendingSignatures(company, jobId), remote) { pending, server ->
            pending.asSequence().mapNotNull {
                runCatching { JSONObject(it.payload) }.getOrNull()
            }.firstOrNull { it.optString("storagePath") == signaturePath }
                ?.optString("driverName")?.takeIf { it.isNotBlank() } ?: server
        }
    }

    // Candidate contract: job-scoped immutable driverActivity records. Enable in
    // production only after FW Dispatch's matching rules and reader are deployed.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observeDriverNotes(jobId: String): Flow<List<DriverJobNote>> {
        val company = _activeCompanyId.value ?: return kotlinx.coroutines.flow.flowOf(emptyList())
        val remote = callbackFlow<List<DriverJobNote>> {
            trySend(emptyList())
            val listener = paths.jobs(company).document(jobId).collection("driverActivity")
                .whereEqualTo("kind", "NOTE").addSnapshotListener { snapshot, _ ->
                    if (snapshot != null) trySend(snapshot.documents.mapNotNull { doc ->
                        val note = doc.getString("note") ?: return@mapNotNull null
                        DriverJobNote(doc.id, note, doc.getString("driverName") ?: doc.getString("driverId").orEmpty(),
                            doc.getLong("capturedAt") ?: 0L, false)
                    })
                }
            awaitClose { listener.remove() }
        }
        return combine(dao.observeCompanyPendingSync(company), remote) { pending, server ->
            val local = pending.filter { it.type == "DRIVER_NOTE" && it.targetId == jobId }.mapNotNull {
                runCatching {
                    val data = JSONObject(it.payload)
                    DriverJobNote(data.getString("operationId"), data.getString("note"),
                        data.getString("driverName"), data.getLong("capturedAt"), true)
                }.getOrNull()
            }
            (server + local).distinctBy { it.id }.sortedByDescending { it.capturedAt }
        }
    }

    fun addDriverNote(jobId: String, text: String, onSaved: (Boolean) -> Unit) {
        viewModelScope.launch {
            val company = _activeCompanyId.value ?: return@launch onSaved(false)
            val session = activeSessionKey ?: return@launch onSaved(false)
            val uid = auth.currentUser?.uid ?: return@launch onSaved(false)
            val driver = settingsDataStore.driverDocumentId.firstOrNull().orEmpty()
            val fleet = settingsDataStore.fleetNumber.firstOrNull().orEmpty()
            val note = text.trim()
            if (note.isBlank() || note.length > 2000 || driver.isBlank() || fleet.isBlank()) return@launch onSaved(false)
            try {
                check(activeSessionKey == session && auth.currentUser?.uid == uid)
                database.withTransaction {
                    val job = dao.getJobById(company, jobId) ?: error("Job not cached")
                    check(job.fleetNumber == fleet)
                    val operation = UUID.randomUUID().toString()
                    val captured = System.currentTimeMillis()
                    val payload = JSONObject().put("operationId", operation).put("kind", "NOTE")
                        .put("companyId", company).put("jobId", jobId).put("fleetNumber", fleet)
                        .put("driverId", driver).put("driverUid", uid)
                        .put("driverName", _signedInDriverName.value.ifBlank { driver })
                        .put("note", note).put("capturedAt", captured)
                    dao.insertPendingSync(PendingSync(companyId = company, type = "DRIVER_NOTE",
                        targetId = jobId, payload = payload.toString(), createdAt = captured))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                onSaved(false)
                return@launch
            }
            runCatching { OfflineSync.schedule(getApplication()) }
            if (activeSessionKey == session) onSaved(true)
        }
    }

    fun checkForUpdates() = appUpdater.check()

    fun syncNow() = OfflineSync.retryNow(getApplication())

    fun downloadUpdate(manifest: UpdateManifest) = appUpdater.download(manifest)

    fun installUpdate(manifest: UpdateManifest, apk: File): String? = appUpdater.openInstaller(manifest, apk)

    fun savePrestart(fleet: String, items: List<PrestartItem>, notes: String, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch {
            val companyId = _activeCompanyId.value ?: return@launch onComplete(false)
            val now = Date()
            val dateStr = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(now)
            val timeStr = SimpleDateFormat("HH-mm-ss", Locale.getDefault()).format(now)
            val docId = "${dateStr}_$timeStr"
            
            val checklistMap = items.associate { 
                it.part to if (it.isNumberInput) it.value else it.status 
            }
            
            val payload = mapOf(
                "items" to checklistMap,
                "notes" to notes,
                "timestamp" to System.currentTimeMillis(),
                "date" to dateStr,
                "time" to timeStr
            )

            val data = JSONObject().apply { payload.forEach { (key, value) -> put(key, value) } }
            queueSync(companyId, "PRESTART", docId, JSONObject().put("fleet", fleet).put("data", data))
            settingsDataStore.rememberCompletedPrestart(companyId, fleet, dateStr)
            _prestartRequired.value = false
            _prestartCheckError.value = null
            withContext(Dispatchers.Main) { onComplete(true) }
        }
    }

    fun searchAndClaimWharfJob(rego: String, onResult: (Boolean, String?) -> Unit) {
        val upperRego = rego.trim().uppercase()
        val companyId = _activeCompanyId.value ?: return onResult(false, "Driver session error.")
        if (BuildConfig.DEBUG) Log.d("FleetDebug", "Wharf Scan: Searching for $upperRego")
        
        paths.jobs(companyId)
            .whereEqualTo("rego", upperRego)
            .whereEqualTo("status", JobStatus.ONSCAN.name)
            .get()
            .addOnSuccessListener { snapshot ->
                if (!snapshot.isEmpty) {
                    val doc = snapshot.documents[0]
                    val jobId = doc.id
                    
                    viewModelScope.launch {
                        val currentFleet = settingsDataStore.fleetNumber.firstOrNull() ?: ""
                        if (currentFleet.isEmpty()) {
                            withContext(Dispatchers.Main) { onResult(false, "Driver session error.") }
                            return@launch
                        }

                        if (_activeCompanyId.value != companyId) {
                            withContext(Dispatchers.Main) { onResult(false, "Company selection changed.") }
                            return@launch
                        }
                        paths.jobs(companyId).document(jobId)
                            .update(mapOf(
                                "status" to JobStatus.ACCEPTED.name,
                                "fleetNumber" to currentFleet
                            ))
                            .addOnSuccessListener {
                                if (BuildConfig.DEBUG) Log.d("FleetDebug", "Wharf Scan: Job $jobId claimed by $currentFleet")
                                viewModelScope.launch { withContext(Dispatchers.Main) { onResult(true, null) } }
                            }
                            .addOnFailureListener { e ->
                                if (BuildConfig.DEBUG) Log.e("FleetDebug", "Wharf Scan: Claim failed: ${e.message}")
                                viewModelScope.launch { withContext(Dispatchers.Main) { onResult(false, "Failed to claim.") } }
                            }
                    }
                } else {
                    onResult(false, "No 'ONSCAN' job found for '$upperRego'")
                }
            }
            .addOnFailureListener { e ->
                onResult(false, "Search failed: ${e.localizedMessage}")
            }
    }

    fun updateJobStatus(jobId: String, status: JobStatus) {
        val companyId = _activeCompanyId.value ?: return
        if (BuildConfig.DEBUG) Log.d("FleetDebug", "Updating job $jobId to status: ${status.name}")
        viewModelScope.launch {
            dao.updateJobStatus(companyId, jobId, status)
            _jobs.value = _jobs.value.map { if (it.companyId == companyId && it.id == jobId) it.copy(status = status) else it }
            queueSync(companyId, "JOB_STATUS", jobId, JSONObject().put("status", status.name))
        }
    }

    fun clearDoneJobs(onComplete: (Boolean) -> Unit) {
        val companyId = _activeCompanyId.value ?: return onComplete(false)
        val fleet = _jobs.value.firstOrNull()?.fleetNumber
            ?: return onComplete(true)
        val doneJobs = _jobs.value.filter { it.status == JobStatus.DONE }
        if (doneJobs.isEmpty()) return onComplete(true)

        viewModelScope.launch {
            doneJobs.forEach { job ->
                queueSync(companyId, "CLEAR_JOB", job.id, JSONObject().put("fleet", fleet))
            }
            _jobs.value = _jobs.value.filterNot { it.status == JobStatus.DONE }
            withContext(Dispatchers.Main) { onComplete(true) }
        }
        return

        val batches = doneJobs.chunked(450)

        fun commitBatch(index: Int) {
            if (index >= batches.size) {
                onComplete(true)
                return
            }

            val batch = firestore.batch()
            batches[index].forEach { job ->
                batch.update(
                    paths.jobs(companyId).document(job.id),
                    "clearedFromFleets",
                    FieldValue.arrayUnion(fleet)
                )
            }
            batch.commit()
                .addOnSuccessListener { commitBatch(index + 1) }
                .addOnFailureListener { error ->
                    if (BuildConfig.DEBUG) Log.e("FleetDebug", "Failed to clear completed jobs", error)
                    onComplete(false)
                }
        }

        commitBatch(0)
    }

    fun prepareVerifiedJob(jobId: String, identifier: String, delivery: Boolean, onResult: (Long, String?) -> Unit) {
        viewModelScope.launch {
            val companyId = _activeCompanyId.value ?: return@launch onResult(0, "Driver session error.")
            val sessionKey = activeSessionKey ?: return@launch onResult(0, "Driver session error.")
            val fleet = settingsDataStore.fleetNumber.firstOrNull() ?: return@launch onResult(0, "Fleet unavailable.")
            try {
                val selected = _jobs.value.firstOrNull { it.companyId == companyId && it.id == jobId && it.fleetNumber == fleet }
                    ?: error("Job is no longer in this truck's list.")
                check(VehicleLookup.matching(listOf(selected), identifier, jobId).isNotEmpty()) { "Vehicle identifier does not match." }
                val folderId = database.withTransaction {
                    val job = dao.getJobById(companyId, jobId) ?: error("Job has not been saved on this device yet.")
                    check(job.fleetNumber == fleet && VehicleLookup.eligible(job, delivery)) { "Job status or assignment changed." }
                    check(VehicleLookup.matching(listOf(job), identifier, jobId).isNotEmpty()) { "Vehicle identifier changed." }
                    // Never re-link another booking's photos/checklist by registration alone.
                    val id = dao.getFoldersByJobId(companyId, jobId).firstOrNull()?.id
                        ?: dao.insertFolder(Folder(companyId = companyId, name = job.rego, jobId = jobId))
                    check(id > 0) { "Could not create vehicle record." }
                    if (!delivery && job.status == JobStatus.NEW) {
                        dao.insertPendingSync(PendingSync(companyId = companyId, type = "JOB_STATUS",
                            targetId = jobId, payload = JSONObject().put("status", JobStatus.ACCEPTED.name).toString()))
                        dao.updateJobStatus(companyId, jobId, JobStatus.ACCEPTED)
                    }
                    id
                }
                runCatching { OfflineSync.schedule(getApplication()) }
                if (activeSessionKey != sessionKey) return@launch
                if (!delivery) _jobs.value = _jobs.value.map {
                    if (it.companyId == companyId && it.id == jobId && it.status == JobStatus.NEW)
                        it.copy(status = JobStatus.ACCEPTED) else it
                }
                onResult(folderId, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onResult(0L, e.localizedMessage ?: "Could not verify vehicle.")
            }
        }
    }

    // Retain the public helper for any existing callers; never reuse folders by rego.
    fun getOrCreateFolderForJob(jobId: String, rego: String, onResult: (Long, String?) -> Unit) {
        val delivery = _jobs.value.firstOrNull { it.id == jobId }?.status == JobStatus.PICKED_UP
        prepareVerifiedJob(jobId, rego, delivery, onResult)
    }

    private fun safeStorageSegment(value: String): String =
        value.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").take(80).ifBlank { "unknown" }

    private fun evidencePhase(job: Job): String =
        if (job.status == JobStatus.NEW || job.status == JobStatus.ACCEPTED || job.status == JobStatus.ONSCAN) "pickup" else "delivery"

    private fun mediaContentType(file: File, isVideo: Boolean): String = when (file.extension.lowercase()) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        "heic", "heif" -> "image/heic"
        "mp4" -> "video/mp4"
        "mov" -> "video/quicktime"
        else -> if (isVideo) "video/mp4" else "image/jpeg"
    }

    private fun mainResult(callback: (Boolean, String?) -> Unit, success: Boolean, message: String?) {
        viewModelScope.launch { withContext(Dispatchers.Main) { callback(success, message) } }
    }

    private fun evidenceErrorText(error: Throwable): String =
        (error.localizedMessage ?: error.message ?: "Unknown upload error").take(300)

    private fun recordEvidenceFailure(companyId: String, jobId: String, evidenceId: String, error: Throwable) {
        paths.evidence(companyId, jobId).document(evidenceId).set(
            mapOf(
                "status" to "failed",
                "error" to evidenceErrorText(error),
                "updatedAt" to FieldValue.serverTimestamp()
            ),
            SetOptions.merge()
        )
    }

    fun submitSignoff(jobId: String, isDriver: Boolean, name: String, bitmap: android.graphics.Bitmap, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch {
            val companyId = _activeCompanyId.value ?: return@launch onComplete(false)
            val sessionKey = activeSessionKey ?: return@launch onComplete(false)
            val uid = auth.currentUser?.uid ?: return@launch onComplete(false)
            val driverId = settingsDataStore.driverDocumentId.firstOrNull().orEmpty()
            val fleet = settingsDataStore.fleetNumber.firstOrNull().orEmpty()
            // The account identifies the operator; the customer is a separate signer.
            val operatorName = _signedInDriverName.value.ifBlank { driverId }
            val signer = if (isDriver) operatorName else name.trim()
            if (jobId.isBlank() || signer.isBlank() || driverId.isBlank() || fleet.isBlank()) return@launch onComplete(false)
            val role = if (isDriver) "driver" else "customer"
            val expected = if (isDriver) JobStatus.ACCEPTED else JobStatus.PICKED_UP
            val nextStatus = if (isDriver) JobStatus.PICKED_UP else JobStatus.DONE
            val evidenceId = "$role-signature"
            val capturedAt = System.currentTimeMillis()
            val captureId = UUID.randomUUID().toString()
            val storagePath = "companies/${safeStorageSegment(companyId)}/drivers/${safeStorageSegment(uid)}/jobs/${safeStorageSegment(jobId)}/evidence/signatures/$evidenceId-$captureId.png"
            // Each capture has an immutable private file and its own cloud object.
            val file = File(getApplication<Application>().filesDir,
                "signatures/${safeStorageSegment(companyId)}/${safeStorageSegment(jobId)}/$evidenceId-$captureId.png")
            try {
                withContext(Dispatchers.IO) {
                    check(file.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
                    val atomic = AtomicFile(file)
                    val output = atomic.startWrite()
                    try {
                        check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output))
                        atomic.finishWrite(output)
                    } catch (error: Exception) {
                        atomic.failWrite(output)
                        throw error
                    }
                }
                check(activeSessionKey == sessionKey && auth.currentUser?.uid == uid)
                val payload = JSONObject()
                    .put("file", file.absolutePath).put("storagePath", storagePath)
                    .put("evidenceId", evidenceId).put("name", signer)
                    .put("driverUid", uid).put("driverId", driverId).put("fleet", fleet)
                    .put("driverName", operatorName).put("captureId", captureId)
                    .put("capturedAt", capturedAt)
                    .put("nameField", if (isDriver) "driverName" else "customerName")
                    .put("pathField", if (isDriver) "driverSignaturePath" else "customerSignaturePath")
                    .put("status", nextStatus.name)
                // Status and durable queue commit together, or neither commits.
                database.withTransaction {
                    val job = dao.getJobById(companyId, jobId) ?: error("Job is not cached")
                    check(job.fleetNumber == fleet && job.status == expected) { "Job status or fleet changed" }
                    dao.insertPendingSync(PendingSync(companyId = companyId, type = "SIGNATURE",
                        targetId = jobId, payload = payload.toString(), createdAt = capturedAt))
                    if (isDriver) dao.markJobAsPickedUp(companyId, jobId, signer, storagePath)
                    else dao.markJobAsDone(companyId, jobId, signer, storagePath)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (BuildConfig.DEBUG) Log.e("FleetDebug", "Local signature could not be committed", error)
                onComplete(false)
                return@launch
            }
            // Do not report a failed sign-off if scheduling fails after the local commit.
            // App/session startup also re-arms the durable queue.
            runCatching { OfflineSync.schedule(getApplication()) }
            if (activeSessionKey == sessionKey) {
                _jobs.value = _jobs.value.map {
                    if (it.companyId == companyId && it.id == jobId) {
                        if (isDriver) it.copy(driverName = signer, driverSignatureUrl = storagePath, status = nextStatus)
                        else it.copy(customerName = signer, customerSignatureUrl = storagePath, status = nextStatus)
                    } else it
                }
                onComplete(true)
            }
        }
    }

    fun updateFolderChecklist(folderId: Long, checklistJson: String?, onLocalSaved: () -> Unit = {}) {
        viewModelScope.launch {
            val companyId = _activeCompanyId.value ?: return@launch
            if (BuildConfig.DEBUG) Log.d("FleetDebug", "Updating folder checklist for folder: $folderId")
            dao.updateFolderChecklist(companyId, folderId, checklistJson)
            withContext(Dispatchers.Main) { onLocalSaved() }
            
            val folder = dao.getFolderByIdOnce(companyId, folderId)
            folder?.jobId?.let { jobId ->
                if (jobId.isNotEmpty() && checklistJson != null) {
                    val job = dao.getJobById(companyId, jobId)
                    if (job != null) {
                        if (BuildConfig.DEBUG) Log.d("FleetDebug", "Updating job $jobId checklist. Current job status: ${job.status}")
                        val checklistList = try {
                            val items = Json.decodeFromString<List<ChecklistItem>>(checklistJson)
                            items.map { item ->
                                val map = mutableMapOf<String, Any>(
                                    "part" to item.part,
                                    "status" to item.status
                                )
                                if (!item.otherDetails.isNullOrBlank()) {
                                    map["status"] = "${item.status}${if (item.isTextFieldOnly) "" else " (${item.otherDetails})"}"
                                }
                                if (item.isTextFieldOnly) {
                                    map["isTextFieldOnly"] = true
                                    map["status"] = item.otherDetails ?: "OK"
                                }
                                map
                            }
                        } catch (e: Exception) {
                            emptyList<Map<String, Any>>()
                        }

                        val isPickup = job.status == JobStatus.ACCEPTED || job.status == JobStatus.NEW
                        val fieldName = if (isPickup) "pickupChecklist" else "dropoffChecklist"
                        if (isPickup) dao.updateJobPickupChecklist(companyId, jobId, checklistJson)
                        else dao.updateJobDeliveryChecklist(companyId, jobId, checklistJson)
                        val array = JSONArray().apply {
                            checklistList.forEach { row -> put(JSONObject().apply { row.forEach { (k, v) -> put(k, v) } }) }
                        }
                        queueSync(companyId, "CHECKLIST", jobId, JSONObject()
                            .put("field", fieldName).put("json", checklistJson).put("items", array))
                    }
                }
            }
        }
    }

    fun createFolder(name: String, onFolderCreated: (Long) -> Unit) {
        viewModelScope.launch {
            val companyId = _activeCompanyId.value ?: return@launch
            val folderId = dao.insertFolder(Folder(companyId = companyId, name = name))
            withContext(Dispatchers.Main) { onFolderCreated(folderId) }
        }
    }

    fun getFolderById(folderId: Long): Flow<Folder?> {
        val companyId = _activeCompanyId.value ?: return kotlinx.coroutines.flow.flowOf(null)
        return dao.getFolderById(companyId, folderId)
    }

    suspend fun getFoldersByName(name: String): List<Folder> {
        val companyId = _activeCompanyId.value ?: return emptyList()
        return dao.getFoldersByName(companyId, name)
    }

    fun getMediaForFolder(folderId: Long): Flow<List<MediaAsset>> {
        val companyId = _activeCompanyId.value ?: return kotlinx.coroutines.flow.flowOf(emptyList())
        return dao.getMediaForFolder(companyId, folderId)
    }

    fun addMediaAsset(
        folderId: Long,
        filePath: String,
        isVideo: Boolean,
        onUploadComplete: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val companyId = _activeCompanyId.value ?: return@launch
            val folder = dao.getFolderByIdOnce(companyId, folderId) ?: return@launch
            val jobId = folder.jobId
            val job = jobId?.takeIf { it.isNotBlank() }?.let { dao.getJobById(companyId, it) }
            val phase = job?.let(::evidencePhase)
            val assetId = dao.insertMediaAsset(
                MediaAsset(
                    folderId = folderId,
                    filePath = filePath,
                    isVideo = isVideo,
                    jobId = jobId,
                    evidencePhase = phase,
                    cloudState = if (job == null) "LOCAL_ONLY" else "PENDING"
                )
            )
            val asset = dao.getMediaByIdOnce(companyId, assetId)
            if (asset == null || job == null) {
                mainResult(onUploadComplete, true, "Saved on this phone. This media is not linked to a dispatched job.")
                return@launch
            }
            OfflineSync.schedule(getApplication())
            mainResult(onUploadComplete, true, if (isVideo) "Video saved and queued for FW Dispatch." else "Photo saved and queued for FW Dispatch.")
        }
    }

    fun retryMediaUpload(mediaId: Long, onUploadComplete: (Boolean, String?) -> Unit = { _, _ -> }) {
        viewModelScope.launch {
            val companyId = _activeCompanyId.value
                ?: return@launch mainResult(onUploadComplete, false, "Driver session is unavailable.")
            val asset = dao.getMediaByIdOnce(companyId, mediaId)
                ?: return@launch mainResult(onUploadComplete, false, "The local photo could not be found.")
            val jobId = asset.jobId
                ?: dao.getFolderByIdOnce(companyId, asset.folderId)?.jobId
                ?: return@launch mainResult(onUploadComplete, false, "This photo is not linked to a dispatched job.")
            val job = dao.getJobById(companyId, jobId)
                ?: return@launch mainResult(onUploadComplete, false, "The linked job is no longer available on this phone.")
            dao.updateMediaCloudState(companyId, asset.id, asset.evidenceId, asset.evidencePhase, "PENDING", asset.storagePath, null, null)
            OfflineSync.schedule(getApplication())
            mainResult(onUploadComplete, true, "Upload queued. It will sync when a connection is available.")
        }
    }

    private suspend fun uploadMediaAsset(
        companyId: String,
        asset: MediaAsset,
        job: Job,
        onUploadComplete: (Boolean, String?) -> Unit
    ) {
        val file = File(asset.filePath)
        if (!file.exists()) {
            dao.updateMediaCloudState(companyId, asset.id, asset.evidenceId, asset.evidencePhase, "FAILED", asset.storagePath, null, "Local file is missing")
            mainResult(onUploadComplete, false, "The local photo file is missing.")
            return
        }
        if (storageResult.isFailure) {
            val error = storageResult.exceptionOrNull() ?: IllegalStateException("Firebase Storage is unavailable")
            dao.updateMediaCloudState(companyId, asset.id, asset.evidenceId, asset.evidencePhase, "FAILED", asset.storagePath, null, evidenceErrorText(error))
            mainResult(onUploadComplete, false, "Saved on this phone, but Firebase Storage is unavailable.")
            return
        }

        val driverId = settingsDataStore.driverDocumentId.firstOrNull().orEmpty()
        val driverUid = auth.currentUser?.uid.orEmpty()
        if (driverId.isBlank() || driverUid.isBlank()) {
            val error = IllegalStateException("The secure driver session has expired")
            dao.updateMediaCloudState(companyId, asset.id, asset.evidenceId, asset.evidencePhase, "FAILED", asset.storagePath, null, evidenceErrorText(error))
            mainResult(onUploadComplete, false, "Your secure driver session has expired. Sign in again, then tap Retry.")
            return
        }
        val fleet = settingsDataStore.fleetNumber.firstOrNull().orEmpty()
        val phase = asset.evidencePhase ?: evidencePhase(job)
        val evidenceId = asset.evidenceId ?: "media-${safeStorageSegment(driverId.ifBlank { fleet })}-${asset.id}"
        val extension = file.extension.lowercase().ifBlank { if (asset.isVideo) "mp4" else "jpg" }
        val securePrefix = "companies/${safeStorageSegment(companyId)}/drivers/${safeStorageSegment(driverUid)}/jobs/${safeStorageSegment(job.id)}/evidence/"
        val storagePath = asset.storagePath?.takeIf { it.startsWith(securePrefix) }
            ?: "$securePrefix$phase/$evidenceId.${safeStorageSegment(extension)}"
        val contentType = mediaContentType(file, asset.isVideo)
        val evidenceDoc = paths.evidence(companyId, job.id).document(evidenceId)
        val pending = mapOf(
            "type" to if (asset.isVideo) "video" else "photo",
            "phase" to phase,
            "companyId" to companyId,
            "jobId" to job.id,
            "driverId" to driverId,
            "driverUid" to driverUid,
            "fleetNumber" to fleet,
            "status" to "uploading",
            "storagePath" to storagePath,
            "contentType" to contentType,
            "originalName" to file.name,
            "notes" to (asset.notes ?: ""),
            "capturedAt" to asset.timestamp,
            "updatedAt" to FieldValue.serverTimestamp()
        )

        dao.updateMediaCloudState(companyId, asset.id, evidenceId, phase, "UPLOADING", storagePath, null, null)
        evidenceDoc.set(pending, SetOptions.merge())
            .addOnSuccessListener {
                val storageRef = storage.reference.child(storagePath)
                val metadata = StorageMetadata.Builder()
                    .setContentType(contentType)
                    .setCustomMetadata("companyId", companyId)
                    .setCustomMetadata("jobId", job.id)
                    .setCustomMetadata("evidenceId", evidenceId)
                    .setCustomMetadata("phase", phase)
                    .setCustomMetadata("driverId", driverId)
                    .setCustomMetadata("driverUid", driverUid)
                    .build()
                storageRef.putFile(Uri.fromFile(file), metadata)
                    .addOnSuccessListener {
                        firestore.runBatch { batch ->
                            batch.set(
                                evidenceDoc,
                                mapOf(
                                    "status" to "ready",
                                    "error" to "",
                                    "uploadedAt" to FieldValue.serverTimestamp(),
                                    "updatedAt" to FieldValue.serverTimestamp()
                                ),
                                SetOptions.merge()
                            )
                            batch.update(paths.jobs(companyId).document(job.id), mapOf("evidenceUpdatedAt" to FieldValue.serverTimestamp()))
                        }.addOnSuccessListener {
                            viewModelScope.launch {
                                dao.updateMediaCloudState(companyId, asset.id, evidenceId, phase, "READY", storagePath, null, null)
                                mainResult(onUploadComplete, true, if (asset.isVideo) "Video uploaded to FW Dispatch." else "Photo uploaded to FW Dispatch.")
                            }
                        }.addOnFailureListener { error ->
                            recordEvidenceFailure(companyId, job.id, evidenceId, error)
                            viewModelScope.launch {
                                dao.updateMediaCloudState(companyId, asset.id, evidenceId, phase, "FAILED", storagePath, null, evidenceErrorText(error))
                                mainResult(onUploadComplete, false, "Saved on this phone, but FW Dispatch could not record the upload. Tap Retry in the gallery.")
                            }
                        }
                    }
                    .addOnFailureListener { error ->
                        recordEvidenceFailure(companyId, job.id, evidenceId, error)
                        viewModelScope.launch {
                            dao.updateMediaCloudState(companyId, asset.id, evidenceId, phase, "FAILED", storagePath, null, evidenceErrorText(error))
                            mainResult(onUploadComplete, false, "Saved on this phone, but upload failed. Tap Retry in the gallery when signal returns.")
                        }
                    }
            }
            .addOnFailureListener { error ->
                viewModelScope.launch {
                    dao.updateMediaCloudState(companyId, asset.id, evidenceId, phase, "FAILED", storagePath, null, evidenceErrorText(error))
                    mainResult(onUploadComplete, false, "Saved on this phone, but the upload record could not be created. Tap Retry in the gallery.")
                }
            }
    }

    fun deleteMediaAsset(mediaId: Long) {
        viewModelScope.launch {
            _activeCompanyId.value?.let { dao.deleteMediaAsset(it, mediaId) }
        }
    }

    fun updateMediaNotes(mediaId: Long, notes: String?) {
        viewModelScope.launch {
            val companyId = _activeCompanyId.value ?: return@launch
            dao.updateMediaNotes(companyId, mediaId, notes)
            dao.getMediaByIdOnce(companyId, mediaId)?.let { syncEvidenceNotes(companyId, it, notes) }
        }
    }

    fun updateLastMediaNote(folderId: Long, notes: String?) {
        viewModelScope.launch {
            val companyId = _activeCompanyId.value ?: return@launch
            dao.updateLastMediaNoteForFolder(companyId, folderId, notes)
            dao.getLatestMediaForFolderOnce(companyId, folderId)?.let { syncEvidenceNotes(companyId, it, notes) }
        }
    }

    private fun syncEvidenceNotes(companyId: String, asset: MediaAsset, notes: String?) {
        val jobId = asset.jobId ?: return
        val evidenceId = asset.evidenceId ?: return
        paths.evidence(companyId, jobId).document(evidenceId).set(
            mapOf("notes" to (notes ?: ""), "updatedAt" to FieldValue.serverTimestamp()),
            SetOptions.merge()
        )
    }

    fun getMediaById(mediaId: Long): Flow<MediaAsset?> {
        val companyId = _activeCompanyId.value ?: return kotlinx.coroutines.flow.flowOf(null)
        return dao.getMediaById(companyId, mediaId)
    }

    fun setTimestampEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsDataStore.setTimestampEnabled(enabled)
        }
    }

    fun setDateFormat(format: String) {
        viewModelScope.launch {
            settingsDataStore.setDateFormat(format)
        }
    }

    fun setGpsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsDataStore.setGpsEnabled(enabled)
        }
    }

    fun setDarkMode(mode: String) {
        viewModelScope.launch {
            settingsDataStore.setDarkMode(mode)
        }
    }

    fun setImageQuality(quality: Int) {
        viewModelScope.launch {
            settingsDataStore.setImageQuality(quality)
        }
    }

    fun setShareSummaryEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsDataStore.setShareSummaryEnabled(enabled)
        }
    }

    fun setCaptureFeedbackEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsDataStore.setCaptureFeedbackEnabled(enabled)
        }
    }

    fun deleteFolder(folderId: Long) {
        viewModelScope.launch {
            val companyId = _activeCompanyId.value ?: return@launch
            val outputDirectory = File(getApplication<Application>().filesDir, "folders/$folderId")
            if (outputDirectory.exists()) {
                outputDirectory.deleteRecursively()
            }
            dao.deleteFolder(companyId, folderId)
        }
    }

    fun exportVehicleZip(folderId: Long, onResult: (File?) -> Unit) {
        viewModelScope.launch {
            val companyId = _activeCompanyId.value ?: return@launch withContext(Dispatchers.Main) { onResult(null) }
            val folder = dao.getFolderByIdOnce(companyId, folderId)
            val assets = dao.getMediaForFolderOnce(companyId, folderId)
            if (folder != null) {
                val exportManager = ExportManager(getApplication())
                val zipFile = exportManager.exportVehicle(folder, assets)
                withContext(Dispatchers.Main) { onResult(zipFile) }
            } else {
                withContext(Dispatchers.Main) { onResult(null) }
            }
        }
    }

    fun exportFullBackup(onResult: (File?) -> Unit) {
        viewModelScope.launch {
            val companyId = _activeCompanyId.value ?: return@launch withContext(Dispatchers.Main) { onResult(null) }
            val folders = dao.getAllFoldersOnce(companyId)
            val allAssets = dao.getAllMediaAssetsOnce(companyId)
            val exportManager = ExportManager(getApplication())
            val zipFile = exportManager.exportFullBackup(folders, allAssets)
            withContext(Dispatchers.Main) { onResult(zipFile) }
        }
    }

    fun importFullBackup(zipFile: File, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch {
            val companyId = _activeCompanyId.value ?: return@launch onComplete(false)
            val exportManager = ExportManager(getApplication())
            exportManager.unzipAndImport(
                zipFile,
                onImportMetadata = { metadata, baseDir ->
                    viewModelScope.launch {
                        try {
                            metadata.folders.forEach { folder ->
                                val existing = dao.getFoldersByName(companyId, folder.name)
                                val folderToInsert = if (existing.any { it.createdAt == folder.createdAt }) {
                                    null 
                                } else {
                                    folder.copy(id = 0, companyId = companyId)
                                }

                                if (folderToInsert != null) {
                                    val newFolderId = dao.insertFolder(folderToInsert)
                                    val relatedAssets = metadata.mediaAssets.filter { it.folderId == folder.id }
                                    
                                    val destFolder = File(getApplication<Application>().filesDir, "folders/$newFolderId")
                                    destFolder.mkdirs()

                                    relatedAssets.forEach { asset ->
                                        val fileName = File(asset.filePath).name
                                        val sourceFile = exportManager.findFileInDir(baseDir, fileName)
                                        
                                        if (sourceFile != null) {
                                            val destFile = File(destFolder, fileName)
                                            sourceFile.copyTo(destFile, overwrite = true)
                                            dao.insertMediaAsset(asset.copy(id = 0, folderId = newFolderId, filePath = destFile.absolutePath))
                                        }
                                    }
                                }
                            }
                            onComplete(true)
                        } catch (e: Exception) {
                            onComplete(false)
                        } finally {
                            baseDir.deleteRecursively()
                        }
                    }
                },
                onFail = {
                    viewModelScope.launch { withContext(Dispatchers.Main) { onComplete(false) } }
                }
            )
        }
    }
}
