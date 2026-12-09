package nz.co.fordwalls.transportercam

import android.content.Context
import android.net.Uri
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.StorageMetadata
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.flow.firstOrNull
import nz.co.fordwalls.transportercam.database.AppDatabase
import org.json.JSONObject
import java.io.File

/** Drains durable local changes only while Android has a network connection. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    companion object {
        private val drainMutex = Mutex()
    }

    override suspend fun doWork(): Result = drainMutex.withLock { drainQueue() }

    private suspend fun drainQueue(): Result {
        val user = FirebaseAuth.getInstance().currentUser ?: return Result.success()
        val settings = SettingsDataStore(applicationContext)
        val company = settings.selectedCompanyId.firstOrNull().orEmpty()
        val driverId = settings.driverDocumentId.firstOrNull().orEmpty()
        val fleet = settings.fleetNumber.firstOrNull().orEmpty()
        if (company.isBlank() || driverId.isBlank() || fleet.isBlank()) return Result.success()
        val dao = AppDatabase.getDatabase(applicationContext).transporterDao()
        val db = FirebaseFirestore.getInstance(FirebaseApp.getInstance(), "transport")
        val paths = TenantFirestorePaths(db)

        var retry = false
        val blocked = mutableSetOf<String>()
        for (item in dao.getPendingSync(Int.MAX_VALUE)) {
            if (item.companyId != company || (item.targetId in blocked && item.type != "DRIVER_NOTE")) continue
            if (FirebaseAuth.getInstance().currentUser?.uid != user.uid) return Result.success()
            try {
                val value = JSONObject(item.payload)
                if (item.type == "SIGNATURE") {
                    val uid = value.optString("driverUid", value.getString("storagePath").split('/').getOrNull(3).orEmpty())
                    if (uid != user.uid ||
                        value.optString("driverId", driverId) != driverId ||
                        value.optString("fleet", fleet) != fleet ||
                        dao.getJobById(company, item.targetId)?.fleetNumber != fleet) {
                        dao.markPendingSyncFailed(item.id, "Waiting for the original driver and fleet session")
                        blocked.add(item.targetId)
                        continue // Keep the original driver's evidence until that session is available.
                    }
                }
                when (item.type) {
                    "JOB_STATUS" -> {
                        val jobRef = paths.jobs(item.companyId).document(item.targetId)
                        val requested = value.getString("status")
                        db.runTransaction { transaction ->
                            val job = transaction.get(jobRef)
                            check(job.get("fleetNumber")?.toString() == fleet) { "Job belongs to a different fleet" }
                            val status = job.getString("status")
                            when {
                                status == requested -> Unit
                                requested == "ACCEPTED" && status in listOf("PICKED_UP", "DONE") -> Unit
                                requested == "ACCEPTED" && status == "NEW" -> transaction.update(jobRef, "status", requested)
                                else -> error("Queued status conflicts with server status")
                            }
                            null
                        }.await()
                    }
                    "CHECKLIST" -> paths.jobs(item.companyId).document(item.targetId).update(
                        mapOf(value.getString("field") to value.getJSONArray("items").toMaps(),
                            value.getString("field") + "Json" to value.getString("json"))
                    ).await()
                    "PRESTART" -> paths.prestarts(item.companyId, value.getString("fleet"))
                        .document(item.targetId).set(value.getJSONObject("data").toMap()).await()
                    "SIGNATURE" -> uploadSignature(db, paths, item.companyId, item.targetId, value, user.uid, driverId, fleet, item.createdAt)
                    "CLEAR_JOB" -> paths.jobs(item.companyId).document(item.targetId)
                        .update("clearedFromFleets", FieldValue.arrayUnion(value.getString("fleet"))).await()
                    "DRIVER_NOTE" -> {
                        if (value.getString("driverUid") != user.uid || value.getString("driverId") != driverId ||
                            value.getString("fleetNumber") != fleet) {
                            dao.markPendingSyncFailed(item.id, "Waiting for the original driver session")
                            continue
                        }
                        require(value.getString("companyId") == company && value.getString("jobId") == item.targetId)
                        require(value.getString("kind") == "NOTE" && value.getString("note").length in 1..2000)
                        val job = paths.jobs(company).document(item.targetId)
                        val doc = job.collection("driverActivity").document(value.getString("operationId"))
                        stage("Driver note: publish") {
                            db.runTransaction { tx ->
                                val assigned = tx.get(job)
                                val existing = tx.get(doc)
                                check(assigned.get("fleetNumber")?.toString() == fleet)
                                val record = value.toMap()
                                if (existing.exists()) {
                                    check(record.all { (key, expected) -> existing.get(key) == expected ||
                                        (expected is Number && (existing.get(key) as? Number)?.toLong() == expected.toLong()) }) {
                                        "Existing note has different content; retained locally"
                                    }
                                } else {
                                    tx.set(doc, record + ("syncedAt" to FieldValue.serverTimestamp()))
                                }
                                null
                            }.await()
                        }
                    }
                    else -> error("Unsupported queued operation; retained")
                }
                dao.deletePendingSync(item.id)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                dao.markPendingSyncFailed(item.id, (if (error is SyncStageException) error.message.orEmpty() else syncErrorCode(error)).take(300))
                if (item.type != "DRIVER_NOTE") blocked.add(item.targetId)
                retry = true
            }
        }

        // Media rows are themselves a durable upload queue.
        for (asset in dao.getMediaAwaitingUpload()) {
            val jobId = asset.jobId ?: continue
            val folder = dao.getFolderByIdOnceForWorker(asset.folderId) ?: continue
            val job = dao.getJobById(folder.companyId, jobId) ?: continue
            if (folder.companyId != company || job.fleetNumber != fleet || jobId in blocked) continue
            if (FirebaseAuth.getInstance().currentUser?.uid != user.uid) return Result.success()
            try {
                val user = FirebaseAuth.getInstance().currentUser ?: return Result.retry()
                val file = File(asset.filePath)
                if (!file.isFile) {
                    dao.updateMediaCloudState(folder.companyId, asset.id, asset.evidenceId, asset.evidencePhase,
                        "FAILED", asset.storagePath, null, "Saved media file is missing; record retained")
                    continue
                }
                val evidenceId = asset.evidenceId ?: "media-$driverId-${asset.id}"
                val phase = asset.evidencePhase ?: if (job.status.name in listOf("NEW", "ACCEPTED", "ONSCAN")) "pickup" else "delivery"
                val ext = file.extension.ifBlank { if (asset.isVideo) "mp4" else "jpg" }
                val storagePath = asset.storagePath ?: "companies/${folder.companyId}/drivers/${user.uid}/jobs/$jobId/evidence/$phase/$evidenceId.$ext"
                if (storagePath.split('/').getOrNull(3) != user.uid) {
                    dao.updateMediaCloudState(folder.companyId, asset.id, evidenceId, phase,
                        "FAILED", storagePath, null, "Waiting for the original driver's upload session")
                    continue
                }
                val evidence = paths.evidence(folder.companyId, jobId).document(evidenceId)
                val settings = SettingsDataStore(applicationContext)
                val driverId = settings.driverDocumentId.firstOrNull().orEmpty()
                val fleet = settings.fleetNumber.firstOrNull().orEmpty()
                evidence.set(mapOf("type" to if (asset.isVideo) "video" else "photo", "phase" to phase,
                    "companyId" to folder.companyId, "jobId" to jobId, "driverId" to driverId,
                    "driverUid" to user.uid, "fleetNumber" to fleet,
                    "status" to "uploading", "storagePath" to storagePath,
                    "capturedAt" to asset.timestamp, "notes" to (asset.notes ?: "")), SetOptions.merge()).await()
                val metadata = StorageMetadata.Builder()
                    .setContentType(if (asset.isVideo) "video/mp4" else "image/jpeg")
                    .setCustomMetadata("companyId", folder.companyId).setCustomMetadata("jobId", jobId)
                    .setCustomMetadata("evidenceId", evidenceId).setCustomMetadata("phase", phase)
                    .setCustomMetadata("driverId", driverId).setCustomMetadata("driverUid", user.uid).build()
                FirebaseStorage.getInstance().reference.child(storagePath).putFile(Uri.fromFile(file), metadata).await()
                evidence.set(mapOf("status" to "ready", "uploadedAt" to FieldValue.serverTimestamp()), SetOptions.merge()).await()
                dao.updateMediaCloudState(folder.companyId, asset.id, evidenceId, phase, "READY", storagePath, null, null)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                dao.updateMediaCloudState(folder.companyId, asset.id, asset.evidenceId, asset.evidencePhase,
                    "FAILED", asset.storagePath, null, syncErrorCode(error).take(300))
                retry = true
            }
        }
        return if (retry) Result.retry() else Result.success()
    }

    private suspend fun uploadSignature(
        db: FirebaseFirestore, paths: TenantFirestorePaths, companyId: String, jobId: String,
        value: JSONObject, uid: String, driverId: String, fleet: String, queuedAt: Long
    ) {
        val file = File(value.getString("file"))
        val storagePath = value.getString("storagePath")
        val evidenceId = value.getString("evidenceId")
        val pickup = evidenceId == "driver-signature"
        require(pickup || evidenceId == "customer-signature")
        val expected = if (pickup) "ACCEPTED" else "PICKED_UP"
        val next = if (pickup) "PICKED_UP" else "DONE"
        val nameField = if (pickup) "driverName" else "customerName"
        val pathField = if (pickup) "driverSignaturePath" else "customerSignaturePath"
        val name = value.getString("name")
        val capturedAt = value.optLong("capturedAt", queuedAt)
        require(value.getString("status") == next)
        require(storagePath.startsWith("companies/") && storagePath.split('/').getOrNull(3) == uid)
        require(FirebaseAuth.getInstance().currentUser?.uid == uid)
        val job = paths.jobs(companyId).document(jobId)
        val evidence = paths.evidence(companyId, jobId).document(evidenceId)
        val remote = stage("Signature: read server job") { job.get(Source.SERVER).await() }
        check(remote.get("fleetNumber")?.toString() == fleet) { "Job is no longer assigned to this fleet" }
        val current = remote.getString("status")
        val alreadyApplied = (current == next || (pickup && current == "DONE")) &&
            remote.getString(pathField) == storagePath && remote.getString(nameField) == name
        check(current == expected || alreadyApplied) { "Signature conflicts with current server job status; retained on device" }
        if (alreadyApplied && stage("Signature: check acknowledged evidence") {
                val saved = evidence.get(Source.SERVER).await()
                saved.getString("status") == "ready" && saved.getString("storagePath") == storagePath &&
                    saved.getString("driverUid") == uid
            }) return
        require(file.isFile && file.length() > 0) { "The saved signature file is missing" }
        val operatorName = value.optString("driverName").ifBlank { if (pickup) name else driverId }
        val captureId = value.optString("captureId", storagePath)
        val record = mapOf(
            "type" to "signature", "phase" to if (pickup) "pickup" else "delivery",
            "signerRole" to if (pickup) "driver" else "customer", "signerName" to name,
            "companyId" to companyId, "jobId" to jobId, "driverId" to driverId,
            "driverUid" to uid, "driverName" to operatorName, "fleetNumber" to fleet, "capturedAt" to capturedAt,
            "captureId" to captureId,
            "notes" to if (pickup) "Collected by $operatorName" else "Delivered by $operatorName; customer signer: $name",
            "status" to "uploading", "storagePath" to storagePath, "contentType" to "image/png",
            "updatedAt" to FieldValue.serverTimestamp()
        )
        // Reserve this phase for this exact capture. Two drivers cannot overwrite each other's sign-off.
        stage("Signature: reserve evidence") { db.runTransaction { transaction ->
            val currentJob = transaction.get(job)
            val existing = transaction.get(evidence)
            val status = currentJob.getString("status")
            check(currentJob.get("fleetNumber")?.toString() == fleet)
            val applied = (status == next || (pickup && status == "DONE")) &&
                currentJob.getString(pathField) == storagePath && currentJob.getString(nameField) == name
            check(status == expected || applied) { "Another driver has already completed this phase" }
            check(!existing.exists() ||
                (existing.getString("driverUid") == uid &&
                 existing.getString("storagePath") == storagePath &&
                 existing.getString("captureId")?.let { it == captureId } != false)) {
                "Another signature is already reserved for this phase; retained locally for review"
            }
            transaction.set(evidence, record, SetOptions.merge())
            null
        }.await() }
        val metadata = StorageMetadata.Builder().setContentType("image/png")
            .setCustomMetadata("companyId", companyId).setCustomMetadata("jobId", jobId)
            .setCustomMetadata("evidenceId", evidenceId).setCustomMetadata("driverId", driverId)
            .setCustomMetadata("driverUid", uid).build()
        stage("Signature: upload PNG") {
            FirebaseStorage.getInstance().reference.child(storagePath).putFile(Uri.fromFile(file), metadata).await()
        }
        // Job and ready evidence are published together, with a fresh server status check.
        stage("Signature: commit job status and evidence") { db.runTransaction { transaction ->
            val snapshot = transaction.get(job)
            val reserved = transaction.get(evidence)
            check(reserved.getString("driverUid") == uid &&
                reserved.getString("storagePath") == storagePath &&
                reserved.getString("captureId") == captureId) { "Signature reservation changed" }
            check(snapshot.get("fleetNumber")?.toString() == fleet)
            val status = snapshot.getString("status")
            val applied = (status == next || (pickup && status == "DONE")) &&
                snapshot.getString(pathField) == storagePath && snapshot.getString(nameField) == name
            check(status == expected || applied) { "Server job changed during signature upload" }
            val update = mutableMapOf<String, Any>(
                nameField to name, pathField to storagePath, "evidenceUpdatedAt" to FieldValue.serverTimestamp())
            if (status == expected) update["status"] = next
            transaction.update(job, update)
            transaction.set(evidence, mapOf("status" to "ready", "error" to "",
                "uploadedAt" to FieldValue.serverTimestamp(), "updatedAt" to FieldValue.serverTimestamp()), SetOptions.merge())
            null
        }.await() }
    }

    private suspend fun <T> stage(label: String, action: suspend () -> T): T = try {
        action()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        throw SyncStageException(label, error)
    }
}

private fun org.json.JSONArray.toMaps(): List<Map<String, Any>> = (0 until length()).map { getJSONObject(it).toMap() }
private fun JSONObject.toMap(): Map<String, Any> = keys().asSequence().associateWith { key ->
    when (val value = get(key)) {
        is JSONObject -> value.toMap()
        is org.json.JSONArray -> value.toMaps()
        else -> value
    }
}
