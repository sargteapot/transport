package nz.co.fordwalls.transportercam

/** Local queue information only; no credentials, image paths or payloads are displayed. */
data class SyncQueueEntry(val label: String, val detail: String, val needsAttention: Boolean = false)

internal fun syncErrorCode(error: Throwable): String = when (error) {
    is com.google.firebase.firestore.FirebaseFirestoreException -> "Firestore ${error.code.name}"
    is com.google.firebase.storage.StorageException -> "Storage error ${error.errorCode}"
    else -> error.message?.take(180) ?: error.javaClass.simpleName
}

internal class SyncStageException(val stage: String, cause: Throwable) :
    Exception("$stage: ${syncErrorCode(cause)}", cause)
