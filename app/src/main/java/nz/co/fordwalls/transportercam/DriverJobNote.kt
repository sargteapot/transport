package nz.co.fordwalls.transportercam

data class DriverJobNote(
    val id: String,
    val text: String,
    val author: String,
    val capturedAt: Long,
    val pending: Boolean
)
