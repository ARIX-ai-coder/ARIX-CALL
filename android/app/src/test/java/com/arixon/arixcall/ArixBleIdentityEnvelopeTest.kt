package com.arixon.arixcall

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ArixBleIdentityEnvelopeTest {
    @Test fun roundTripsIdentityEnvelope() {
        val packet = ArixBleIdentityEnvelope.encode("1234567890", "0987654321", "hello")
        assertEquals("hello", ArixBleIdentityEnvelope.decode(packet, "1234567890", "0987654321"))
    }

    @Test fun rejectsSenderUidMismatch() {
        val packet = ArixBleIdentityEnvelope.encode("1234567890", "0987654321", "hello")
        assertThrows(IllegalArgumentException::class.java) {
            ArixBleIdentityEnvelope.decode(packet, "1111111111", "0987654321")
        }
    }

    @Test fun rejectsRecipientUidMismatch() {
        val packet = ArixBleIdentityEnvelope.encode("1234567890", "0987654321", "hello")
        assertThrows(IllegalArgumentException::class.java) {
            ArixBleIdentityEnvelope.decode(packet, "1234567890", "1111111111")
        }
    }

    @Test fun rejectsTamperedBodyLength() {
        val packet = ArixBleIdentityEnvelope.encode("1234567890", "0987654321", "hello")
        packet[25] = 0
        assertThrows(IllegalArgumentException::class.java) {
            ArixBleIdentityEnvelope.decode(packet, "1234567890", "0987654321")
        }
    }
}
