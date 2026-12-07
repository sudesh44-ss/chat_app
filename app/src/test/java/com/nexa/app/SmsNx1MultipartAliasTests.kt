package com.nexa.app

import com.nexa.app.core.sms.nx1.Nx1
import com.nexa.app.core.sms.nx1.Nx1Codec
import com.nexa.app.core.sms.nx1.Nx1ParseResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Inbound `NX1M:` multipart alias: peers that emit `NX1M:<msgId>:<part>/<total>:<payload>` must
 * land in the exact same strict parse/decrypt path as the canonical `NX1:` form.
 */
class SmsNx1MultipartAliasTests {

    private val messageId = Nx1Codec.newMessageId()
    private val payload = "AAECAwQFBgcICQoLDA0ODw"

    @Test
    fun multipartAlias_parsesIntoTheSameMessagePacket() {
        val result = Nx1Codec.parse("NX1M:$messageId:2/3:$payload")

        assertTrue("expected a message packet, got $result", result is Nx1ParseResult.Message)
        val packet = (result as Nx1ParseResult.Message).packet
        assertEquals(messageId, packet.messageId)
        assertEquals(1, packet.partIndex) // 1-based wire index -> 0-based internal
        assertEquals(3, packet.totalParts)
        assertEquals(Nx1.VERSION_MESSAGE, packet.version)
    }

    @Test
    fun multipartAlias_rejectsMalformedTokens() {
        assertTrue(Nx1Codec.parse("NX1M:$messageId:1/2") is Nx1ParseResult.Invalid)
        assertTrue(Nx1Codec.parse("NX1M:shortid:1/2:$payload") is Nx1ParseResult.Invalid)
        assertTrue(Nx1Codec.parse("NX1M:$messageId:0/2:$payload") is Nx1ParseResult.Invalid)
        assertTrue(Nx1Codec.parse("NX1M:$messageId:3/2:$payload") is Nx1ParseResult.Invalid)
        assertTrue(Nx1Codec.parse("NX1M:$messageId:1/2:!!!!") is Nx1ParseResult.Invalid)
    }

    @Test
    fun extractTokens_findsCanonicalAndAliasTokensInOneBody() {
        val canonical = Nx1Codec.encodeMessage(
            com.nexa.app.core.sms.nx1.Nx1MessagePacket(
                version = Nx1.VERSION_MESSAGE,
                messageId = messageId,
                partIndex = 0,
                totalParts = 1,
                payload = com.nexa.app.core.sms.nx1.Nx1Base64Url.decode(payload)!!
            )
        )
        val alias = "NX1M:$messageId:2/2:$payload"
        val body = "Bank OTP 123456\n$canonical  and then $alias\nnormal text again"

        val tokens = Nx1Codec.extractTokens(body)
        assertEquals(listOf(canonical, alias), tokens)
        // Both decode cleanly.
        assertEquals(2, Nx1Codec.parseBody(body).count { it is Nx1ParseResult.Message })
    }

    @Test
    fun extractTokens_ignoresNonNx1Text() {
        val body = "Your OTP is 482913. NX1 is not mentioned here. Do not share."
        assertTrue(Nx1Codec.extractTokens(body).isEmpty())
        assertTrue(Nx1Codec.parseBody(body).isEmpty())
    }
}
