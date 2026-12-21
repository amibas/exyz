package net.exyz.app.model

internal enum class DownloadLocation { PRIVATE, DOWNLOADS, PICTURES, MOVIES }

internal data class DownloadPreferences(
    val maxConcurrent: Int = DEFAULT_MAX_CONCURRENT,
    val location: DownloadLocation = DownloadLocation.PRIVATE,
    val wifiOnly: Boolean = false,
    val showNotification: Boolean = true,
    val saveNotes: Boolean = true,
) {
    fun normalized() = if (maxConcurrent in MAX_CONCURRENT_OPTIONS) this else copy(maxConcurrent = DEFAULT_MAX_CONCURRENT)

    companion object {
        const val DEFAULT_MAX_CONCURRENT = 3
        val MAX_CONCURRENT_OPTIONS = listOf(1, 2, 3, 5)
    }
}
