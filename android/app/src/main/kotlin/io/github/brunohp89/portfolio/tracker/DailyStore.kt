package io.github.brunohp89.portfolio.tracker

import io.github.brunohp89.portfolio.core.Bar
import io.github.brunohp89.portfolio.data.Cache
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Complete daily bars of each symbol, kept between sessions so the chart opens without downloading
 * the whole history again. Stored in the encrypted cache, gzipped, under a hash of the symbol (the
 * file names do not tell the holdings). Blocking: call it off the main thread.
 */
class DailyStore(private val cache: Cache) {
    private fun name(symbol: String): String {
        val h = MessageDigest.getInstance("SHA-256").digest(("daily|" + symbol).toByteArray())
        return PREFIX + h.take(12).joinToString("") { "%02x".format(it) }
    }

    fun load(symbol: String): List<Bar>? = runCatching {
        val text = cache.get(name(symbol)) ?: return null
        val raw = GZIPInputStream(ByteArrayInputStream(Base64.getDecoder().decode(text))).use { it.readBytes() }
        String(raw).lineSequence().filter { it.isNotBlank() }.map { line ->
            val f = line.split(',')
            Bar(f[0].toLong(), f[1].toDouble(), f[2].toDouble(), f[3].toDouble(), f[4].toDouble())
        }.toList()
    }.getOrNull()

    fun save(symbol: String, bars: List<Bar>) {
        val text = buildString { for (b in bars) append(b.t).append(',').append(b.o).append(',').append(b.h).append(',').append(b.l).append(',').append(b.c).append('\n') }
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(text.toByteArray()) }
        cache.put(name(symbol), Base64.getEncoder().encodeToString(out.toByteArray()))
    }

    /** Drops the history of symbols no longer held. */
    fun retain(symbols: Collection<String>) {
        val keep = symbols.map { name(it) }.toSet()
        for (n in cache.names(PREFIX)) if (n !in keep) cache.remove(n)
    }

    private companion object { const val PREFIX = "daily-" }
}
