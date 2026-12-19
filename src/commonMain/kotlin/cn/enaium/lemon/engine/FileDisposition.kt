package cn.enaium.lemon.engine

/** How a clean operation disposes of a filesystem target. */
enum class Disposition {
    /** Place the target in the platform user's recoverable trash. */
    TRASH,

    /** Permanently remove the target. */
    PERMANENT,

    /** Move the target to an explicitly supplied destination. */
    MOVE,
}

/** A requested move of one selected filesystem target. */
data class FileMoveRequest(
    val source: String,
    val destination: String? = null,
    val disposition: Disposition = Disposition.MOVE,
)

/** Result of moving one selected filesystem target. */
data class FileMoveReport(
    val request: FileMoveRequest,
    val success: Boolean,
    val bytes: Long = 0L,
    val reason: String? = null,
)
