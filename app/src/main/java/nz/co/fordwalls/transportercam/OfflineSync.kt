package nz.co.fordwalls.transportercam

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager

object OfflineSync {
    const val WORK_NAME = "transporter-offline-sync"

    // A manual retry bypasses an automatic chain's backoff without cancelling
    // a running upload. SyncWorker serializes both work names in one process.
    fun retryNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("transporter-manual-sync", ExistingWorkPolicy.KEEP, request)
    }

    fun schedule(context: Context) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        // Never cancel an in-flight evidence upload when a second signature is saved.
        // A follow-up request also covers items added while the worker is finishing.
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }
}
