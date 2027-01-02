package com.hippo.ehviewer.ui

import com.hippo.ehviewer.client.parser.Torrent
import java.math.BigDecimal
import java.net.URI
import java.net.URISyntaxException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeParseException

private val torrentName = Regex("""(?:[0-9]+-)?([0-9a-fA-F]{40})\.torrent""", RegexOption.IGNORE_CASE)
private val torrentSize = Regex("""([0-9]{1,19}(?:\.[0-9]{1,9})?)\s*([KMGT]i?B|B)""", RegexOption.IGNORE_CASE)

// Only the path's validated info hash crosses the batch clipboard boundary.
private fun Torrent.infoHash(): String? {
    val uri = try {
        URI(url)
    } catch (_: URISyntaxException) {
        return null
    }
    if (uri.host == null || !(uri.scheme.equals("https", true) || uri.scheme.equals("http", true))) return null
    return torrentName.matchEntire(uri.rawPath.substringAfterLast('/'))?.groupValues?.get(1)?.lowercase()
}

internal fun torrentBytes(size: String): BigDecimal? {
    val (amount, unit) = torrentSize.matchEntire(size.trim())?.destructured ?: return null
    val power = "BKMGT".indexOf(unit.first().uppercaseChar())
    val base = if (unit.length == 3) 1024 else 1000
    val bytes = amount.toBigDecimal() * base.toBigDecimal().pow(power)
    return bytes.takeIf { it >= BigDecimal.ONE && it <= Long.MAX_VALUE.toBigDecimal() }
}

private fun publicationTime(posted: String): LocalDateTime? = try {
    if (posted.length == 10) LocalDate.parse(posted).atStartOfDay() else LocalDateTime.parse(posted.replace(' ', 'T'))
} catch (_: DateTimeParseException) {
    null
}

// maxByOrNull returns the first entry in source order on a tie.
private fun <T : Comparable<T>> List<Torrent>.bestHash(rank: (Torrent) -> T?): String? = asSequence().mapNotNull { torrent ->
    if (torrent.outdated) return@mapNotNull null
    val hash = torrent.infoHash() ?: return@mapNotNull null
    val value = rank(torrent) ?: return@mapNotNull null
    hash to value
}.maxByOrNull { it.second }?.first

internal fun List<Torrent>.batchMagnet(mode: BatchTorrentPickMode): String? {
    val hash = when (mode) {
        BatchTorrentPickMode.LARGEST_SIZE -> bestHash { torrentBytes(it.size) }
        BatchTorrentPickMode.LATEST_TIME -> bestHash { publicationTime(it.posted) }
    }
    return hash?.let { "magnet:?xt=urn:btih:$it" }
}
