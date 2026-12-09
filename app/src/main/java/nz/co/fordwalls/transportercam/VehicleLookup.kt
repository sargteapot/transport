package nz.co.fordwalls.transportercam

import nz.co.fordwalls.transportercam.database.Job
import nz.co.fordwalls.transportercam.database.JobStatus

/** Match identifiers exactly after removing display separators, never by partial plate. */
object VehicleLookup {
    fun normalize(value: String): String = value.uppercase(java.util.Locale.ROOT)
        .filter { it in 'A'..'Z' || it in '0'..'9' }

    fun matching(jobs: List<Job>, input: String, jobId: String = ""): List<Job> {
        val key = normalize(input)
        if (key.isEmpty()) return emptyList()
        return jobs.filter {
            (jobId.isBlank() || it.id == jobId) && normalize(it.rego) == key
        }
    }

    fun eligible(job: Job, delivery: Boolean): Boolean =
        if (delivery) job.status == JobStatus.PICKED_UP
        else job.status == JobStatus.NEW || job.status == JobStatus.ACCEPTED
}
