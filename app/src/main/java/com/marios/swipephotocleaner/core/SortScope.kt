package com.marios.swipephotocleaner.core

import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Base64

/** Positive source filters can only narrow the already eligible MediaStore catalog. */
enum class SortRange(val label: String) {
    ALL("All time"), WEEK("Last 7 days"), MONTH("Last 30 days"), YEAR("Last 12 months"),
    THIS_MONTH("This calendar month"), THIS_YEAR("This calendar year"), CUSTOM("Custom dates"), SINCE_LAST("Added since last review");

    fun cutoff(now: Instant, zone: ZoneId): Long? = when (this) {
        ALL, CUSTOM, SINCE_LAST -> null
        WEEK -> now.minus(7, ChronoUnit.DAYS).toEpochMilli()
        MONTH -> now.minus(30, ChronoUnit.DAYS).toEpochMilli()
        YEAR -> now.atZone(zone).minusMonths(12).toInstant().toEpochMilli()
        THIS_MONTH -> now.atZone(zone).toLocalDate().withDayOfMonth(1).atStartOfDay(zone).toInstant().toEpochMilli()
        THIS_YEAR -> now.atZone(zone).toLocalDate().withDayOfYear(1).atStartOfDay(zone).toInstant().toEpochMilli()
    }
}

/** Civil dates are converted at both local midnights, including DST changes. */
data class CalendarRange(val start: LocalDate, val end: LocalDate) {
    init { require(!end.isBefore(start)) }
    fun bounds(zone: ZoneId): Pair<Long, Long> =
        start.atStartOfDay(zone).toInstant().toEpochMilli() to
            (end.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1)
    fun label(): String {
        val full = DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH)
        val month = YearMonth.from(start)
        return when {
            start == month.atDay(1) && end == month.atEndOfMonth() ->
                start.format(DateTimeFormatter.ofPattern("MMM uuuu", Locale.ENGLISH))
            start == end -> start.format(full)
            YearMonth.from(end) == month -> "${start.dayOfMonth}–${end.format(full)}"
            else -> "${start.format(full)} – ${end.format(full)}"
        }
    }
    companion object {
        fun month(month: YearMonth) = CalendarRange(month.atDay(1), month.atEndOfMonth())
        fun fromBounds(start: Long?, end: Long?, zone: ZoneId): CalendarRange? {
            if (start == null || end == null || start > end) return null
            return runCatching { CalendarRange(Instant.ofEpochMilli(start).atZone(zone).toLocalDate(),
                Instant.ofEpochMilli(end).atZone(zone).toLocalDate()) }.getOrNull()
        }
    }
}

fun SortScope.calendarRange(zone: ZoneId = ZoneId.systemDefault()): CalendarRange? =
    if (range == SortRange.CUSTOM) CalendarRange.fromBounds(periodStart, periodEnd, zone) else null

fun SortScope.dateFilterLabel(zone: ZoneId = ZoneId.systemDefault()): String =
    calendarRange(zone)?.label() ?: range.label

/** The media kind is independent of date and album filters. */
enum class MediaKind { PHOTO, VIDEO }

enum class MediaTypeFilter(val label: String, val allSourcesLabel: String) {
    ALL("All", "All media"), PHOTOS("Photos", "All photos"), VIDEOS("Videos", "All videos");

    fun includes(kind: MediaKind): Boolean = when (this) {
        ALL -> true
        PHOTOS -> kind == MediaKind.PHOTO
        VIDEOS -> kind == MediaKind.VIDEO
    }
}

/** All cursors remain descending SortKeys; negate ascending priorities,
 * with unknown sizes/dates always last and END reserved. */
enum class SortOrder(val label: String) {
    NEWEST("Newest first"), OLDEST("Oldest first"), LARGEST("Largest first"), SMALLEST("Smallest first");
    fun value(date: Long, bytes: Long): Long = when (this) {
        NEWEST -> date.coerceAtLeast(0)
        OLDEST -> if (date > 0) -date else Long.MIN_VALUE + 1
        LARGEST -> bytes.coerceAtLeast(0)
        SMALLEST -> if (bytes > 0) -bytes else Long.MIN_VALUE + 1
    }
}

/** Explicit empty selection is distinct from all eligible sources; legacy empty sets retain All. */
data class SortScope(
    val folders: Set<String> = emptySet(),
    val range: SortRange = SortRange.ALL,
    val mediaType: MediaTypeFilter = MediaTypeFilter.PHOTOS,
    val order: SortOrder = SortOrder.NEWEST,
    val periodStart: Long? = null,
    val periodEnd: Long? = null,
    val includeSubfolders: Boolean = false,
    val noAlbumsSelected: Boolean = false,
    val allExcept: Boolean = false
) {
    private val decodedFolders by lazy { folders.mapNotNull(::decodeFolderKey) }
    fun containsFolder(volume: String, path: String): Boolean {
        if (noAlbumsSelected) return false
        if (folders.isEmpty()) return true
        val matches = folderKey(volume, path) in folders ||
            (includeSubfolders && decodedFolders.any { it.first == volume && FolderRules.isWithin(path, it.second) })
        // A corrupt saved omission must not silently broaden a scope.
        return if (allExcept) decodedFolders.size == folders.size && !matches else matches
    }

    fun matchesTime(capture: Long?, modified: Long?, now: Instant, zone: ZoneId, added: Long? = null): Boolean {
        if (range == SortRange.SINCE_LAST) {
            val baseline = periodStart ?: return false
            // DATE_ADDED has second precision. Include the boundary second rather
            // than losing a new import sharing the decision timestamp.
            return added != null && added >= (baseline / 1000L) * 1000L && added <= now.toEpochMilli()
        }
        if (range == SortRange.CUSTOM) {
            // A damaged or incomplete persisted range must never widen the
            // selected source scope to all dates or an open-ended interval.
            val start = periodStart ?: return false
            val end = periodEnd ?: return false
            if (start > end) return false
            return matchesSortTime(capture, modified, start, minOf(end, now.toEpochMilli()))
        }
        return matchesSortTime(capture, modified, range.cutoff(now, zone), now.toEpochMilli())
    }

    /** Ignore inactive date parameters, including stale values saved by older builds. */
    fun normalized(): SortScope = copy(
        periodStart = periodStart.takeIf { range == SortRange.CUSTOM || range == SortRange.SINCE_LAST },
        periodEnd = periodEnd.takeIf { range == SortRange.CUSTOM },
        allExcept = allExcept && folders.isNotEmpty() && !noAlbumsSelected
    )

    // The default retains pre-upgrade cursors. Other scopes have independent
    // Room cursors, so switching albums does not overwrite earlier progress.
    fun cursorKey(mode: String): String {
        val normalized = normalized()
        if (normalized != this) return normalized.cursorKey(mode)
        val legacy = !allExcept && !noAlbumsSelected && order == SortOrder.NEWEST && periodStart == null && periodEnd == null && !includeSubfolders
        if (legacy && folders.isEmpty() && range == SortRange.ALL && mediaType == MediaTypeFilter.PHOTOS) return mode
        // Preserve every previous photo-only scope key, including date/album
        // variants. Distinct prefixed keys isolate video and mixed cursors.
        val prefix = if (mediaType == MediaTypeFilter.PHOTOS) "" else "media:${mediaType.name}:"
        val extra = if (legacy) "" else "order:${order.name}:start:$periodStart:end:$periodEnd:tree:$includeSubfolders:" + if (noAlbumsSelected) "no-albums:" else ""
        val input = (if (allExcept) "all-except:" else "") + extra + prefix + (if (range == SortRange.SINCE_LAST) "added:" else "") + range.name + folders.sorted().joinToString("") { "${it.length}:$it" }
        val hash = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return mode + ":scope:" + Base64.getUrlEncoder().withoutPadding().encodeToString(hash)
    }

    // History follows membership, not the presentation order/cursor. Generate
    // all existing persisted keys, so pre-fix history needs no guessed migration.
    fun historyCursorKeys(mode: String): Set<String> =
        SortOrder.entries.mapTo(HashSet()) { copy(order = it).cursorKey(mode) }

    companion object {
        internal fun decodeFolderKey(key: String): Pair<String, String>? = runCatching {
            val raw = String(Base64.getUrlDecoder().decode(key), Charsets.UTF_8)
            val split = raw.indexOf(':')
            val length = raw.substring(0, split).toInt()
            val start = split + 1
            require(length > 0 && length < raw.length - start)
            val volume = raw.substring(start, start + length)
            val path = raw.substring(start + length)
            // Java's decoder accepts padding and some noncanonical encodings.
            // A persisted omission must round-trip to the exact generated key,
            // or the direct membership check could silently include that folder.
            require(folderKey(volume, path) == key)
            volume to path
        }.getOrNull()

        // Length prefix preserves identity across storage volumes and exact paths.
        // Base64 is safe for persisted preference strings, even for unusual names.
        fun folderKey(volume: String, path: String): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(
                "${volume.length}:$volume$path".toByteArray(Charsets.UTF_8)
            )
    }
}

fun matchesSortTime(captureMs: Long?, modifiedMs: Long?, cutoffMs: Long?, nowMs: Long): Boolean {
    if (cutoffMs == null) return true
    val date = captureMs?.takeIf { it > 0 } ?: modifiedMs?.takeIf { it > 0 } ?: return false
    return date in cutoffMs..nowMs
}

/** Account for verified historical operations only once when the moved media
 * remains eligible in this exact scope. Neither deferred nor blocked media is
 * a completed classification. Counts are work items, not freed storage. */
data class SortWorkProgress(
    val currentScope: Int,
    val currentPending: Int,
    val currentKept: Int,
    val currentProcessed: Int,
    val processedOutsideScope: Int
) {
    val totalWork = currentScope.toLong() + processedOutsideScope
    val completed = currentPending.toLong() + currentKept + currentProcessed + processedOutsideScope
    val fraction: Float = if (totalWork == 0L) 0f else
        (completed.toDouble() / totalWork).toFloat().coerceIn(0f, 1f)
}

/** Eligibility is independent of cursor filters and temporary similarity groups. */
fun baseSortMode(mode: String): String = mode.substringBefore(":scope:").substringBefore(":similar:")

/** Ordinary sorting includes completed work from nested groups in the exact
 * source/time/media scope. A group has only its own historical receipts.
 * Never match another pair or date/album/media filter by base mode alone. */
fun matchesHistoryScope(eventMode: String?, ordinaryKeys: Set<String>, groupId: String?): Boolean {
    if (eventMode == null || eventMode.substringBefore(":similar:") !in ordinaryKeys) return false
    return groupId == null || eventMode.substringAfter(":similar:", missingDelimiterValue = "") == groupId
}

/** Historical work absent from the current exact identity membership, regardless
 * of current classification. Multiple receipts for one exact identity count once. */
fun <T> historicalOutsideScope(history: Iterable<T>, current: Set<T>): Int =
    history.toSet().count { it !in current }
