package nz.co.fordwalls.transportercam

import nz.co.fordwalls.transportercam.database.Job
import nz.co.fordwalls.transportercam.database.JobStatus
import kotlin.math.*

/** Planning only: no job status changes or server writes. */
internal object DriverRoutePlanner {
    enum class Action { LOAD, UNLOAD }
    data class Stop(val job: Job, val action: Action) {
        val key: String get() = action.name + ":" + job.id
        val address: String get() = if (action == Action.LOAD) job.pickupAddress else job.deliveryAddress
    }
    data class Point(val lat: Double, val lon: Double) {
        init { require(lat.isFinite() && lon.isFinite() && abs(lat) <= 90 && abs(lon) <= 180) }
    }

    fun active(jobs: List<Job>): List<Stop> {
        val unique = jobs.filter { it.id.isNotBlank() }.distinctBy { it.id }
        val waiting = unique.filter { it.status == JobStatus.NEW || it.status == JobStatus.ACCEPTED }
        val aboard = unique.filter { it.status == JobStatus.PICKED_UP }
        return waiting.map { Stop(it, Action.LOAD) } +
            (aboard + waiting).map { Stop(it, Action.UNLOAD) }
    }

    fun reconcile(jobs: List<Job>, saved: List<String>): List<Stop> {
        val all = active(jobs)
        val byKey = all.associateBy { it.key }
        // A saved delivery can outlive its pickup step (e.g. after a job reset).
        // Restore only missing loads. Explicit load choices retain their precedence.
        val explicit = saved.toSet()
        val ordered = mutableListOf<Stop>()
        for (key in saved) {
            val stop = byKey[key] ?: continue
            val pickup = "LOAD:" + stop.job.id
            if (stop.action == Action.UNLOAD && pickup !in explicit) {
                byKey[pickup]?.let { ordered.add(it) }
            }
            ordered.add(stop)
        }
        val remaining = (ordered + all).distinctBy { it.key }.toMutableList()
        val result = mutableListOf<Stop>()
        while (remaining.isNotEmpty()) {
            val index = remaining.indexOfFirst { eligible(it, remaining) }
            result.add(remaining.removeAt(index))
        }
        return result
    }

    private fun eligible(stop: Stop, remaining: List<Stop>): Boolean =
        stop.action == Action.LOAD || remaining.none { it.job.id == stop.job.id && it.action == Action.LOAD }

    fun move(stops: List<Stop>, index: Int, delta: Int): List<Stop> {
        val target = index + delta
        if (index !in stops.indices || target !in stops.indices) return stops
        val next = stops.toMutableList()
        next.add(target, next.removeAt(index))
        val pendingLoads = next.filter { it.action == Action.LOAD }.map { it.job.id }.toMutableSet()
        for (stop in next) {
            if (stop.action == Action.LOAD) pendingLoads.remove(stop.job.id)
            else if (stop.job.id in pendingLoads) return stops
        }
        return next
    }

    fun distance(a: Point, b: Point): Double {
        val x = Math.toRadians(b.lat - a.lat)
        val y = Math.toRadians(b.lon - a.lon)
        val h = sin(x / 2).pow(2) + cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(y / 2).pow(2)
        return 6371 * 2 * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    /** Collections' nearest-stop heuristic, with pickup-before-delivery precedence.
     * Unresolved addresses are never silently dropped. */
    fun suggest(stops: List<Stop>, origin: Point, points: Map<String, Point>, keepUnloadOrder: Boolean = false): List<Stop>? {
        if (stops.any { points[it.address] == null }) return null
        if (keepUnloadOrder) return fitLoads(stops, origin, points)
        val remaining = stops.toMutableList()
        val result = mutableListOf<Stop>()
        var at = origin
        while (remaining.isNotEmpty()) {
            val next = remaining.filter { eligible(it, remaining) }
                .minByOrNull { distance(at, points.getValue(it.address)) } ?: return null
            remaining.remove(next)
            result.add(next)
            at = points.getValue(next.address)
        }
        return result
    }

    /** Retain the driver's unloading sequence and fit each outstanding collection
     * into the lowest additional estimated distance before its own delivery. */
    private fun fitLoads(stops: List<Stop>, origin: Point, points: Map<String, Point>): List<Stop>? {
        val route = stops.filter { it.action == Action.UNLOAD }.toMutableList()
        val loads = stops.filter { it.action == Action.LOAD }
        // Place loads for earlier deliveries first; stable order for equal costs.
        for (load in loads.sortedBy { load -> route.indexOfFirst { it.job.id == load.job.id && it.action == Action.UNLOAD } }) {
            val deliveryIndex = route.indexOfFirst { it.job.id == load.job.id && it.action == Action.UNLOAD }
            if (deliveryIndex < 0) return null
            val point = points.getValue(load.address)
            val best = (0..deliveryIndex).minByOrNull { index ->
                val previous = if (index == 0) origin else points.getValue(route[index - 1].address)
                val next = points.getValue(route[index].address)
                distance(previous, point) + distance(point, next) - distance(previous, next)
            } ?: return null
            route.add(best, load)
        }
        return route
    }
}
