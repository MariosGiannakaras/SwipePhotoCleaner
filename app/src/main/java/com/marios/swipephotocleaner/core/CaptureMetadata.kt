package com.marios.swipephotocleaner.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

/** Parse only explicit original-capture fields; do not use the device timezone
 * for an unzoned EXIF value or silently normalize invalid calendar dates. */
private val exifDateTime = DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)
private val exifDay = DateTimeFormatter.ofPattern("uuuu:MM:dd", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)
private val filenameDay = Regex("^(?:IMG|VID|PXL|DSC|Screenshot)[_-](\\d{4})[-_]?(\\d{2})[-_]?(\\d{2})(?=[_ .T-])", RegexOption.IGNORE_CASE)

internal fun parseExifCapture(raw: String?, offsetRaw: String?, fractionRaw: String?): CaptureEvidence? {
    val value = raw?.trim()?.takeIf { it.length in 10..32 } ?: return null
    val day = runCatching { LocalDate.parse(value.take(10), exifDay) }.getOrNull()
        ?.takeIf { it.year in 1..9999 } ?: return null
    if (value.length > 10 && value[10] != ' ') return null
    val time = runCatching { LocalDateTime.parse(value, exifDateTime) }.getOrNull()
        ?: return CaptureEvidence(day, null, null, CaptureEvidenceSource.EXIF_ORIGINAL)
    val fraction = fractionRaw?.trim()?.takeIf { it.isNotEmpty() }
    // Invalid precision cannot authorize an exact repair. Preserve the known day.
    if (fraction != null && (fraction.length > 9 || fraction.any { it !in '0'..'9' }))
        return CaptureEvidence(time.toLocalDate(), null, null, CaptureEvidenceSource.EXIF_ORIGINAL)
    val precise = if (fraction == null) time else time.withNano(fraction.padEnd(9, '0').toInt())
    val offset = offsetRaw?.trim()?.takeIf { it.matches(Regex("[+-]\\d{2}:\\d{2}")) && it != "-00:00" }
        ?.let { runCatching { ZoneOffset.of(it) }.getOrNull() }
    return CaptureEvidence(precise.toLocalDate(), precise, offset, CaptureEvidenceSource.EXIF_ORIGINAL)
}

/** EXIF digitization and general modification fields are not proof of
 * original capture. Preserve their provenance as inspection-only hints. */
internal fun parseExifNonOriginal(raw: String?, offsetRaw: String?, fractionRaw: String?,
    digitized: Boolean): CaptureEvidence? = parseExifCapture(raw, offsetRaw, fractionRaw)?.copy(
        source = if (digitized) CaptureEvidenceSource.EXIF_DIGITIZED_HINT else CaptureEvidenceSource.EXIF_MODIFIED_HINT)

/** The generic Android container date can mean creation OR modification.
 * It is not proof of original recording; retain only as unverified evidence. */
internal fun parseContainerDate(raw: String?): CaptureEvidence? {
    val value = raw?.trim()?.takeIf { it.length in 10..40 } ?: return null
    val normalized = if (value.matches(Regex("\\d{8}T\\d{6}(?:\\.\\d{1,9})?Z")))
        value.substring(0,4)+"-"+value.substring(4,6)+"-"+value.substring(6,11)+":"+
            value.substring(11,13)+":"+value.substring(13) else value
    val zoned = runCatching { OffsetDateTime.parse(normalized) }.getOrNull()
    if (zoned != null && zoned.year in 1..9999)
        return CaptureEvidence(zoned.toLocalDate(), zoned.toLocalDateTime(),
            zoned.offset.takeUnless { normalized.endsWith("-00:00") || normalized.endsWith("-00:00:00") },
            CaptureEvidenceSource.VIDEO_CONTAINER_DATE)
    val local = runCatching { LocalDateTime.parse(normalized) }.getOrNull()
    if (local != null && local.year in 1..9999)
        return CaptureEvidence(local.toLocalDate(), local, null, CaptureEvidenceSource.VIDEO_CONTAINER_DATE)
    val day = runCatching { LocalDate.parse(normalized) }.getOrNull()?.takeIf { it.year in 1..9999 }
        ?: return null
    return CaptureEvidence(day, null, null, CaptureEvidenceSource.VIDEO_CONTAINER_DATE)
}

// Samsung camera-style names have no prefix. Require a complete valid clock
// and a delimiter; arbitrary numeric identifiers must not become date hints.
private val cameraFilename = Regex("^(\\d{4})(\\d{2})(\\d{2})_(\\d{2})(\\d{2})(\\d{2})(?=[_ .-]|$)")

internal fun filenameCaptureHint(name: String): CaptureEvidence? {
    val prefixed = filenameDay.find(name)
    val match = prefixed ?: cameraFilename.find(name) ?: return null
    if (prefixed == null && runCatching {
            java.time.LocalTime.of(match.groupValues[4].toInt(),
                match.groupValues[5].toInt(), match.groupValues[6].toInt())
        }.isFailure) return null
    val (year, month, day) = match.destructured
    val date = runCatching { LocalDate.of(year.toInt(), month.toInt(), day.toInt()) }.getOrNull()
        ?.takeIf { it.year in 1..9999 } ?: return null
    return CaptureEvidence(date, null, null, CaptureEvidenceSource.FILENAME)
}

/** Only explicit XMP date claims are extracted; never promote them to verified
 * capture metadata on their own, and never treat edit dates as original. */
internal fun parseXmpDateHint(raw: String?, originalClaim: Boolean): CaptureEvidence? =
    parseContainerDate(raw)?.copy(source = if (originalClaim)
        CaptureEvidenceSource.XMP_ORIGINAL_HINT else CaptureEvidenceSource.XMP_UNVERIFIED)
