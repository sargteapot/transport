package nz.co.fordwalls.transportercam

import nz.co.fordwalls.transportercam.database.Job
import nz.co.fordwalls.transportercam.database.JobStatus
import nz.co.fordwalls.transportercam.DriverRoutePlanner.Point
import org.junit.Assert.*
import org.junit.Test

class DriverRoutePlannerTest {
    private fun job(id: String, status: JobStatus = JobStatus.ACCEPTED) =
        Job(id = id, status = status, pickupAddress = "$id pickup", deliveryAddress = "$id drop")
    private fun keys(stops: List<DriverRoutePlanner.Stop>) = stops.map { it.key }

    @Test fun loadedAndCompletedJobs() {
        assertEquals(listOf("LOAD:a","UNLOAD:b","UNLOAD:a"),
            keys(DriverRoutePlanner.active(listOf(job("a"),job("b",JobStatus.PICKED_UP),job("c",JobStatus.DONE),job("d",JobStatus.ONSCAN)))))
    }
    @Test fun unloadOrderIndependent() {
        val stops = DriverRoutePlanner.active(listOf(job("a"),job("b")))
        assertEquals(listOf("LOAD:a","LOAD:b","UNLOAD:b","UNLOAD:a"), keys(DriverRoutePlanner.move(stops,3,-1)))
        assertEquals(listOf("LOAD:a","UNLOAD:a","LOAD:b","UNLOAD:b"), keys(DriverRoutePlanner.move(stops,2,-1)))
        assertEquals(stops,DriverRoutePlanner.move(stops,0,-1))
        val interleaved = DriverRoutePlanner.move(stops,2,-1)
        assertEquals(interleaved,DriverRoutePlanner.move(interleaved,1,-1))
    }
    @Test fun reconcilePreservesAndRepairsOrder() {
        val jobs = listOf(job("a"),job("b",JobStatus.PICKED_UP),job("c",JobStatus.DONE),job("d"))
        assertEquals(listOf("UNLOAD:b","LOAD:a","LOAD:d","UNLOAD:a","UNLOAD:d"),
            keys(DriverRoutePlanner.reconcile(jobs,listOf("UNLOAD:a","UNLOAD:b","LOAD:c","LOAD:a","LOAD:a"))))
    }
    @Test fun nearestEligibleAndMissingAddresses() {
        val stops = DriverRoutePlanner.active(listOf(job("a"),job("b")))
        val points = mapOf("a pickup" to Point(-43.0,172.0),"a drop" to Point(-43.01,172.0),
            "b pickup" to Point(-44.0,172.0),"b drop" to Point(-43.0,172.0))
        val suggested = DriverRoutePlanner.suggest(stops,Point(-43.0,172.0),points)!!
        assertEquals(listOf("LOAD:a","UNLOAD:a","LOAD:b","UNLOAD:b"),keys(suggested))
        assertNull(DriverRoutePlanner.suggest(stops,Point(-43.0,172.0),points - "b drop"))
    }
}
