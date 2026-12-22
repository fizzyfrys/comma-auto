package ai.comma.auto.device

/** About one minute of a drive. [modifiedAt] is in seconds. */
data class RemoteSegment(val folder: String, val number: Int, val modifiedAt: Long)

data class RemoteDrive(
    /** The comma's own name for the drive, without the segment number. */
    val route: String,
    val segments: List<RemoteSegment>,
) {
    /**
     * When the first remaining minute was saved, in seconds, or null if unknown. New drive names no longer
     * contain a date, and the comma's clock can be wrong until it has been online.
     */
    val savedAt: Long? get() = segments.first().modifiedAt.takeIf { it > 0 }

    /** Each segment is a minute, except that the last one is usually shorter. */
    val minutes: Int get() = segments.size

    /** The comma deletes old segments when it runs out of space. */
    val hasGaps: Boolean get() = segments.first().number != 0 || segments.last().number != segments.size - 1
}

/** Turns the comma's one-minute folders into drives, newest first. */
object RouteGrouper {
    data class Folder(val name: String, val modifiedAt: Long)

    // "00000012--0a1b2c3d4e--5" since 2024, "2023-06-01--12-30-00--5" before that
    private val SEGMENT = Regex("""([0-9a-f]{8}--[0-9a-z]{10}|\d{4}-\d{2}-\d{2}--\d{2}-\d{2}-\d{2})--(\d{1,5})""")

    fun group(folders: List<Folder>): List<RemoteDrive> = folders
        .mapNotNull { folder ->
            val (route, number) = SEGMENT.matchEntire(folder.name)?.destructured ?: return@mapNotNull null
            route to RemoteSegment(folder.name, number.toInt(), folder.modifiedAt)
        }
        .groupBy({ it.first }, { it.second })
        .map { (route, segments) -> RemoteDrive(route, segments.distinctBy { it.number }.sortedBy { it.number }) }
        .sortedWith(compareByDescending<RemoteDrive> { drive -> drive.segments.maxOf { it.modifiedAt } }.thenByDescending { it.route })
}
