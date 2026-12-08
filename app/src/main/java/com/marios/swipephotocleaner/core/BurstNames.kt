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
