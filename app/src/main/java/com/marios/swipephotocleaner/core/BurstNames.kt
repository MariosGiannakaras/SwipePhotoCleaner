package com.marios.swipephotocleaner.core

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

/** Recognize camera-generated burst names, never infer from visual similarity
 * or arbitrary trailing numbers. Folder and volume isolation is required. */
data class BurstName(val sequence: String, val ordinal: Int)

object BurstNames {
    private val samsung = Regex("""(\d{8}_\d{6})_(\d{3})\.(jpe?g|heic|heif)""", RegexOption.IGNORE_CASE)
    private val huawei = Regex("""IMG_(\d{8}_\d{6})_BURST(\d{3})(?:_COVER)?\.(jpe?g|heic|heif)""", RegexOption.IGNORE_CASE)
    private val sony = Regex("""DSC_(\d{4,5})_BURST(\d{17})\.(jpe?g|heic|heif)""", RegexOption.IGNORE_CASE)
    private val date = DateTimeFormatter.ofPattern("uuuuMMdd_HHmmss", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)
    private fun validDate(value: String) = runCatching { LocalDateTime.parse(value, date) }.isSuccess

    private val saved = Regex("""(.+)_saved(?:_([2-9]|[1-9][0-9]|100))?(\.[^.]+)""", RegexOption.IGNORE_CASE)

    /** Protect original siblings, prior policy-renamed siblings and selected-stem
     * collision candidates. A saved name is not proof of an original burst. */
    internal fun protectedPeerName(original: String, candidate: String): Boolean {
        val sequence = parse(original)?.sequence ?: return false
        if (parse(candidate)?.sequence == sequence) return true
        val stem = original.substringBeforeLast('.') + "_saved"
        val extension = original.substringAfterLast('.')
        if (candidate.startsWith(stem, ignoreCase = true) &&
            candidate.substringAfterLast('.').equals(extension, ignoreCase = true)) return true
        val match = saved.matchEntire(candidate) ?: return false
        return parse(match.groupValues[1] + match.groupValues[3])?.sequence == sequence
    }

    fun parse(name: String): BurstName? {
        for ((prefix, pattern) in listOf("samsung" to samsung, "huawei" to huawei)) {
            val match = pattern.matchEntire(name) ?: continue
            val (time, index, ext) = match.destructured
            if (!validDate(time) || index.toInt() == 0) return null
            return BurstName("$prefix:$time:${ext.lowercase(Locale.ROOT)}", index.toInt())
        }
        val match = sony.matchEntire(name) ?: return null
        val (index, time, ext) = match.destructured
        if (!validDate(time.take(8) + "_" + time.substring(8, 14))) return null
        return BurstName("sony:$time:${ext.lowercase(Locale.ROOT)}", index.toInt())
    }
}
