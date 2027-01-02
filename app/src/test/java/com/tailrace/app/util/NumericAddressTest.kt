package com.tailrace.app.util

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.InetAddress

class NumericAddressTest {
    @Test
    fun `addresses in digits are read as the system reads them`() {
        listOf(
            "1.2.3.4", "255.255.255.255", "0.0.0.0", "::", "::1", "2001:db8::1", "fe80::1:2", "2001:db8:0:0:0:0:0:1",
            "2001:DB8:85a3::8a2e:370:7334", "1:2:3:4:5:6:7:8", "1::", "64:ff9b::1.2.3.4", "::ffff:1.2.3.4", "1:2:3:4:5:6:7::",
        ).forEach { assertArrayEquals(it, InetAddress.getByName(it).address, NumericAddress.parse(it)) }
        assertArrayEquals(NumericAddress.parse("fe80::1"), NumericAddress.parse("fe80::1%wlan0"))
    }

    @Test
    fun `anything else is not looked up`() {
        listOf(
            "", "example.com", "dead.beef.cafe.babe", "1.2.3", "1.2.3.4.5", "256.1.1.1", "01.2.3.4", "1.2.3.", "+1.2.3.4",
            "leak.example.com:1", ":", ":::", "1::2::3", "1:2:3:4:5:6:7", "1:2:3:4:5:6:7:8:9", "1:2:3:4:5:6:7:8::", "12345::", "g::1",
            "1.2.3.4::1", "::1.2.3", "1:", ":1", "[::1]",
        ).forEach { assertNull(it, NumericAddress.parse(it)) }
    }
}
