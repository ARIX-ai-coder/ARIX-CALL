package com.arixon.arixcall

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Identity envelope carried INSIDE authenticated Signal ciphertext.
 * UID fields are authenticated by the established peer Signal session.
 */
internal object ArixBleIdentityEnvelope {
    private val MAGIC = byteArrayOf(0x41, 0x52, 0x58, 0x49)
    private const val VERSION: Byte = 1
    private const val UID_BYTES = 10
    private const val HEADER_BYTES = 4 + 1 + UID_BYTES + UID_BYTES + 4
    private const val MAX_BODY_BYTES = 32_768

    fun encode(senderUid: String, recipientUid: String, body: String): ByteArray {
        require(validUid(senderUid) && validUid(recipientUid) && senderUid != recipientUid) {
            "Invalid ARIX sender or recipient UID."
        }
        val payload = body.toByteArray(StandardCharsets.UTF_8)
        require(payload.isNotEmpty() && payload.size <= MAX_BODY_BYTES) {
            "Offline message must contain 1–32768 UTF-8 bytes."
        }
        return ByteBuffer.allocate(HEADER_BYTES + payload.size).order(ByteOrder.BIG_ENDIAN)
            .put(MAGIC).put(VERSION)
            .put(senderUid.toByteArray(StandardCharsets.US_ASCII))
            .put(recipientUid.toByteArray(StandardCharsets.US_ASCII))
            .putInt(payload.size).put(payload).array()
    }

    fun decode(packet: ByteArray, expectedSenderUid: String, expectedRecipientUid: String): String {
        require(validUid(expectedSenderUid) && validUid(expectedRecipientUid) &&
            expectedSenderUid != expectedRecipientUid) { "Invalid expected ARIX identity." }
        require(packet.size >= HEADER_BYTES && packet.size <= HEADER_BYTES + MAX_BODY_BYTES) {
            "Invalid ARIX identity envelope length."
        }
        val input = ByteBuffer.wrap(packet).order(ByteOrder.BIG_ENDIAN)
        val magic = ByteArray(MAGIC.size).also(input::get)
        require(magic.contentEquals(MAGIC)) { "Invalid ARIX identity envelope magic." }
        require(input.get() == VERSION) { "Unsupported ARIX identity envelope version." }
        val sender = ByteArray(UID_BYTES).also(input::get).toString(StandardCharsets.US_ASCII)
        val recipient = ByteArray(UID_BYTES).also(input::get).toString(StandardCharsets.US_ASCII)
        val bodyLength = input.int
        require(sender == expectedSenderUid && recipient == expectedRecipientUid) {
            "ARIX sender or recipient UID does not match the verified Signal peer."
        }
        require(bodyLength in 1..MAX_BODY_BYTES && bodyLength == input.remaining()) {
            "Invalid ARIX identity envelope body length."
        }
        val body = ByteArray(bodyLength).also(input::get)
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString()
    }

    private fun validUid(uid: String): Boolean = uid.matches(Regex("^[0-9]{10}$"))
}
