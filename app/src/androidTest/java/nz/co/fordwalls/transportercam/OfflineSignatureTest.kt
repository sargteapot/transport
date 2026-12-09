package nz.co.fordwalls.transportercam

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import nz.co.fordwalls.transportercam.database.AppDatabase
import nz.co.fordwalls.transportercam.database.Job
import nz.co.fordwalls.transportercam.database.JobStatus
import nz.co.fordwalls.transportercam.database.PendingSync
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineSignatureTest {
    @Test fun fleetHandoverRetainsDistinctSigners() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build().use { db ->
            val dao = db.transporterDao()
            dao.insertJob(Job(companyId = "fordwalls", id = "handover", fleetNumber = "241", status = JobStatus.ACCEPTED))
            db.withTransaction {
                dao.insertPendingSync(PendingSync(companyId = "fordwalls", targetId = "handover", type = "SIGNATURE",
                    payload = """{"driverUid":"driver-a","driverName":"Driver A","name":"Driver A","storagePath":"pickup.png"}"""))
                dao.markJobAsPickedUp("fordwalls", "handover", "Driver A", "pickup.png")
            }
            db.withTransaction {
                dao.insertPendingSync(PendingSync(companyId = "fordwalls", targetId = "handover", type = "SIGNATURE",
                    payload = """{"driverUid":"driver-b","driverName":"Driver B","name":"Customer","storagePath":"delivery.png"}"""))
                dao.markJobAsDone("fordwalls", "handover", "Customer", "delivery.png")
            }
            val job = dao.getJobById("fordwalls", "handover")
            assertEquals("Driver A", job?.driverName)
            assertEquals("Customer", job?.customerName)
            assertEquals("pickup.png", job?.driverSignatureUrl)
            assertEquals("delivery.png", job?.customerSignatureUrl)
            val payloads = dao.getPendingSync().map { org.json.JSONObject(it.payload) }
            assertEquals(listOf("driver-a", "driver-b"), payloads.map { it.getString("driverUid") })
            assertEquals("Driver B", payloads.last().getString("driverName"))
        }
        Unit
    }

    @Test fun pickupAndDeliverySurviveReopenInOrder() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "offline-signature-test.db"
        context.deleteDatabase(dbName)
        fun open() = Room.databaseBuilder(context, AppDatabase::class.java, dbName).build()
        try {
            open().use { db ->
                val dao = db.transporterDao()
                dao.insertJob(Job(companyId = "fordwalls", id = "job", fleetNumber = "241", status = JobStatus.ACCEPTED))
                db.withTransaction {
                    dao.insertPendingSync(PendingSync(companyId = "fordwalls", type = "SIGNATURE", targetId = "job",
                        payload = "pickup", createdAt = 100))
                    dao.markJobAsPickedUp("fordwalls", "job", "Driver", "pickup.png")
                }
                db.withTransaction {
                    dao.insertPendingSync(PendingSync(companyId = "fordwalls", type = "SIGNATURE", targetId = "job",
                        payload = "delivery", createdAt = 100))
                    dao.markJobAsDone("fordwalls", "job", "Customer", "delivery.png")
                }
            }
            open().use { db ->
                val dao = db.transporterDao()
                assertEquals(listOf("pickup", "delivery"), dao.getPendingSync().map { it.payload })
                val job = dao.getJobById("fordwalls", "job")
                assertEquals(JobStatus.DONE, job?.status)
                assertEquals("pickup.png", job?.driverSignatureUrl)
                assertEquals("delivery.png", job?.customerSignatureUrl)
                val failed = runCatching {
                    db.withTransaction {
                        dao.insertPendingSync(PendingSync(companyId = "fordwalls", type = "SIGNATURE", targetId = "job", payload = "bad"))
                        error("simulated interrupted local commit")
                    }
                }
                assertTrue(failed.isFailure)
                assertEquals(2, dao.getPendingSync().size)
            }
        } finally {
            context.deleteDatabase(dbName)
        }
        Unit
    }
}
