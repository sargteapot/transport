package nz.co.fordwalls.transportercam

import org.junit.Assert.*
import org.junit.Test

class MediaUploadBatchTest {
    @Test fun failureOnlyDefersRemainderOfSameJob() {
        val batch = MediaUploadBatch()
        assertFalse(batch.needsRetry)
        val attempted = mutableListOf<String>()
        for (job in listOf("A", "A", "B", "C", "B", "A")) {
            if (batch.blocked(job)) continue
            attempted.add(job)
            if (job != "B") batch.defer(job)
        }
        assertEquals(listOf("A", "B", "C", "B"), attempted)
        assertTrue(batch.needsRetry)
        assertFalse(MediaUploadBatch().blocked("A"))
    }
}
