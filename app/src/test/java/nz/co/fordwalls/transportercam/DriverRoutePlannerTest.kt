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
        assertEquals(listOf("UNLOAD:b","LOAD:a","UNLOAD:a","LOAD:d","UNLOAD:d"),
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

    @Test fun southboundCollectionBeforeInvercargillThenQueenstown() {
        val jobs = listOf(
            job("invercargill", JobStatus.PICKED_UP).copy(deliveryAddress = "Invercargill"),
            job("queenstown", JobStatus.PICKED_UP).copy(deliveryAddress = "Queenstown"),
            job("timaru").copy(pickupAddress = "Timaru", deliveryAddress = "Invercargill")
        )
        val stops = DriverRoutePlanner.reconcile(jobs, listOf("UNLOAD:invercargill","LOAD:timaru","UNLOAD:timaru","UNLOAD:queenstown"))
        val points = mapOf("Timaru" to Point(-44.4,171.25),
            "Invercargill" to Point(-46.41,168.35), "Queenstown" to Point(-45.03,168.66))
        val route = DriverRoutePlanner.suggest(stops, Point(-43.53,172.63), points, keepUnloadOrder = true)!!
        assertEquals(listOf("LOAD:timaru","UNLOAD:invercargill","UNLOAD:timaru","UNLOAD:queenstown"), keys(route))
        assertNull(DriverRoutePlanner.suggest(stops, Point(-43.53,172.63), points - "Timaru", keepUnloadOrder = true))
    }

    @Test fun fixedDeliveryOrderWithMultiplePickups() {
        val jobs = listOf(job("a"), job("b"), job("c", JobStatus.PICKED_UP))
        val stops = DriverRoutePlanner.reconcile(jobs, listOf("UNLOAD:c","UNLOAD:b","UNLOAD:a"))
        val points = mapOf("a pickup" to Point(-43.0,172.0), "a drop" to Point(-46.0,172.0),
            "b pickup" to Point(-44.0,172.0), "b drop" to Point(-45.0,172.0),
            "c drop" to Point(-44.5,172.0))
        val route = DriverRoutePlanner.suggest(stops, Point(-43.0,172.0), points, keepUnloadOrder = true)!!
        val keys = keys(route)
        assertEquals(stops.map { it.key }.toSet(), keys.toSet())
        assertEquals(listOf("UNLOAD:c","UNLOAD:b","UNLOAD:a"), keys.filter { it.startsWith("UNLOAD:") })
        assertTrue(keys.indexOf("LOAD:a") < keys.indexOf("UNLOAD:a"))
        assertTrue(keys.indexOf("LOAD:b") < keys.indexOf("UNLOAD:b"))
    }

    @Test fun restoresMissingLoadsBeforeReplanningAndSurvivesReopen() {
        val jobs = listOf(job("a"), job("b"), job("c", JobStatus.PICKED_UP))
        val saved = listOf("UNLOAD:c", "UNLOAD:b", "UNLOAD:a", "UNLOAD:b", "LOAD:gone")
        val plan = DriverRoutePlanner.reconcile(jobs, saved)
        assertEquals(listOf("UNLOAD:c","LOAD:b","UNLOAD:b","LOAD:a","UNLOAD:a"), keys(plan))
        assertEquals(plan, DriverRoutePlanner.reconcile(jobs, keys(plan)))
        val aboard = jobs.map { if (it.id == "b") it.copy(status = JobStatus.PICKED_UP) else it }
        assertEquals(keys(plan) - "LOAD:b", keys(DriverRoutePlanner.reconcile(aboard, keys(plan))))
    }
}
