package com.tailrace.app.engine.torrent

import android.content.Context
import com.tailrace.app.R
import com.tailrace.app.domain.model.TorrentLive
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.DataInputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.zip.GZIPInputStream
import javax.inject.Inject
import javax.inject.Singleton

/** Which country a torrent's peers are in, from a table in the app: no address is sent anywhere. */
@Singleton
class PeerCountries @Inject constructor(@param:ApplicationContext private val context: Context) {
    /** Read when a torrent's peers are first shown; the flags are left out if it can't be. */
    private val table by lazy {
        runCatching { context.resources.openRawResource(R.raw.countries).use(CountryTable::read) }.getOrNull()
    }

    /** [live] with the country of each peer. Reads the table the first time: not for the main thread. */
    fun addTo(live: TorrentLive): TorrentLive {
        if (live.peers.isEmpty()) return live
        val table = table ?: return live
        return live.copy(peers = live.peers.map { it.copy(country = table.countryOf(it.address)) })
    }
}

/** The ranges of addresses by country (`third_party/countries/build.py` makes the file and describes it). */
internal class CountryTable private constructor(private val codes: List<String>, private val v4: Ranges, private val v6: Ranges) {
    /** Ranges by where they start, each up to the next one, with the country's place in [codes] from 1 (0: none). */
    private class Ranges(val starts: LongArray, val countries: ByteArray) {
        fun find(address: Long): Int {
            val at = starts.binarySearch(address)
            val range = if (at >= 0) at else -at - 2
            return if (range < 0) 0 else countries[range].toInt() and 0xFF
        }
    }

    /** The two letters of the country [address] ("1.2.3.4:6881", "[2001:db8::1]:6881") is registered in, or null. */
    fun countryOf(address: String): String? {
        val host = address.substringBeforeLast(':', "").removePrefix("[").removeSuffix("]").substringBefore('%')
        // Only what is an address in digits: a name would be looked up on the network.
        if (host.isEmpty() || host.any { it !in ADDRESS_CHARS } || (':' !in host && host.count { it == '.' } != 3)) return null
        val ip = runCatching { InetAddress.getByName(host) }.getOrNull()
        // The table fills some of the ranges for home networks with the registry's own country.
        if (ip == null || isPrivate(ip)) return null
        val index = when (ip) {
            is Inet4Address -> v4.find(ByteBuffer.wrap(ip.address).int.toLong() and 0xFFFFFFFFL)
            is Inet6Address -> v6.find(ByteBuffer.wrap(ip.address).long ushr 16)
            else -> 0
        }
        return codes.getOrNull(index - 1)
    }

    /** On a home or a carrier's own network, or no address of a computer at all. */
    private fun isPrivate(ip: InetAddress): Boolean {
        if (ip.isSiteLocalAddress || ip.isLoopbackAddress || ip.isLinkLocalAddress || ip.isAnyLocalAddress || ip.isMulticastAddress) return true
        val b0 = ip.address[0].toInt() and 0xFF
        val b1 = ip.address[1].toInt() and 0xFF
        // 100.64.0.0/10 (carriers), 240.0.0.0/4 (reserved); fc00::/7 (local IPv6).
        return if (ip is Inet4Address) b0 == 100 && b1 in 64..127 || b0 >= 240 else b0 and 0xFE == 0xFC
    }

    companion object {
        private const val ADDRESS_CHARS = "0123456789abcdefABCDEF:."

        fun read(file: InputStream): CountryTable {
            val input = DataInputStream(GZIPInputStream(file).buffered(1 shl 16))
            val codes = List(input.readUnsignedByte()) { String(charArrayOf(input.readByte().toInt().toChar(), input.readByte().toInt().toChar())) }
            return CountryTable(codes, readRanges(input), readRanges(input))
        }

        private fun readRanges(input: DataInputStream): Ranges {
            val count = input.readInt()
            var at = 0L
            val starts = LongArray(count) {
                var shift = 0
                do {
                    val b = input.readUnsignedByte()
                    at += (b and 0x7F).toLong() shl shift
                    shift += 7
                } while (b and 0x80 != 0)
                at
            }
            return Ranges(starts, ByteArray(count).also(input::readFully))
        }
    }
}
