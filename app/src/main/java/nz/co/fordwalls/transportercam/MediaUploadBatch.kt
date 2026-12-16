package nz.co.fordwalls.transportercam

/** One worker pass. Preserve order within each job without stalling other jobs. */
internal class MediaUploadBatch {
    private val delayed = mutableSetOf<String>()
    val needsRetry: Boolean get() = delayed.isNotEmpty()
    fun defer(job: String) { delayed.add(job) }
    fun blocked(job: String) = job in delayed

    companion object {
        const val MISSING = "Local file missing or empty. Restore it or capture replacement evidence."
    }
}
