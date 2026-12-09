package nz.co.fordwalls.transportercam

import nz.co.fordwalls.transportercam.database.Job
import nz.co.fordwalls.transportercam.database.JobStatus
import org.junit.Assert.*
import org.junit.Test

class VehicleLookupTest {
    @Test fun plateSeparatorsAndCaseDoNotPreventMatching() {
        val job = Job(id = "a", rego = "J-FORDW", status = JobStatus.NEW)
        assertEquals(listOf(job), VehicleLookup.matching(listOf(job), " jfordw "))
        assertTrue(VehicleLookup.matching(listOf(job), "FORDW").isEmpty())
    }
    @Test fun duplicateRegistrationsStayDistinctAndPhaseAware() {
        val jobs = listOf(Job(id = "a", rego = "ABC123", status = JobStatus.NEW),
            Job(id = "b", rego = "ABC123", status = JobStatus.ACCEPTED),
            Job(id = "c", rego = "ABC123", status = JobStatus.PICKED_UP))
        val matches = VehicleLookup.matching(jobs, "abc 123")
        assertEquals(listOf("a", "b"), matches.filter { VehicleLookup.eligible(it, false) }.map { it.id })
        assertEquals(listOf("c"), matches.filter { VehicleLookup.eligible(it, true) }.map { it.id })
        assertEquals(listOf("b"), VehicleLookup.matching(jobs, "ABC123", "b").map { it.id })
    }
    @Test fun emptyInputCannotMatchEmptyPlate() {
        assertTrue(VehicleLookup.matching(listOf(Job(rego = "")), "---").isEmpty())
    }
}
