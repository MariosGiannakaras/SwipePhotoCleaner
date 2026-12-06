package com.marios.swipephotocleaner.core

/** Android reports the system trash request as a whole; the app can count
 * individual provider results only while checking the approved rows. */
internal data class TrashNotificationPresentation(
    val total: Int,
    val checked: Int,
    val trashed: Int,
    val percent: Int,
    val title: String,
    val text: String
)

internal fun trashNotificationPresentation(
    total: Int, checked: Int, verified: Int, status: String
): TrashNotificationPresentation {
    val size = total.coerceAtLeast(0)
    val processed = checked.coerceIn(0, size)
    val successful = verified.coerceIn(0, processed)
    val percent = if (size == 0) 0 else (processed * 100L / size).toInt()
    val failed = processed - successful
    val unchecked = size - processed
    val title = when {
        status == "running" -> "Verifying photo trash"
        status == "interrupted" -> "Photo trash interrupted"
        successful != size -> "Photo trash needs review"
        else -> "Photo trash completed"
    }
    val text = if (status == "running") {
        "$percent% checked · $successful/$size trashed"
    } else {
        "$successful/$size trashed · $failed failed checks" +
            if (unchecked > 0) " · $unchecked unchecked" else ""
    }
    return TrashNotificationPresentation(size, processed, successful, percent, title, text)
}
