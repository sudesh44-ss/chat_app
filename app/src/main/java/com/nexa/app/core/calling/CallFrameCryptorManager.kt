package com.nexa.app.core.calling

import com.nexa.app.core.crypto.X3dhHandshakeEngine
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Manages E2EE WebRTC FrameCryptor media encryption keys with monotonic keyIndex rotation,
 * keeping previous keys active during a 3-second overlap window to eliminate audio clicks/static
 * across cell tower handovers and ICE restarts.
 */
class CallFrameCryptorManager(
    private val masterCallMediaKey: ByteArray
) {
    private val currentKeyIndex = AtomicInteger(0)
    private val random = SecureRandom()

    private var activeKey: ByteArray = deriveKeyForIndex(0)
    private var previousKey: ByteArray? = null
    private var previousKeyExpiryTimestamp: Long = 0L

    /**
     * Derives an isolated 32-byte frame key using HKDF-SHA256:
     * Key_i = HKDF-Expand(masterCallMediaKey, "NexaFrameKey:" + keyIndex, 32)
     */
    private fun deriveKeyForIndex(index: Int): ByteArray {
        val info = "NexaFrameKey:$index".toByteArray(StandardCharsets.UTF_8)
        return X3dhHandshakeEngine.hkdfExtractAndExpand(
            salt = ByteArray(0),
            ikm = masterCallMediaKey,
            info = info,
            length = 32
        )
    }

    /**
     * Rotates to next monotonic key index on ICE restart, keeping previous key
     * valid for 3 seconds to decode in-flight packets seamlessly.
     */
    @Synchronized
    fun rotateKeyOnIceRestart(): Int {
        val nextIndex = currentKeyIndex.incrementAndGet()
        previousKey = activeKey
        previousKeyExpiryTimestamp = System.currentTimeMillis() + 3000L // 3-second overlap window
        activeKey = deriveKeyForIndex(nextIndex)
        return nextIndex
    }

    fun getCurrentKeyIndex(): Int = currentKeyIndex.get()

    /**
     * Encrypts raw media frame payload using AES-256-GCM.
     * Output format: [1 byte keyIndex][12 bytes IV][Ciphertext + 16 bytes AuthTag]
     */
    fun encryptFrame(frameData: ByteArray): ByteArray {
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val key = synchronized(this) { activeKey }
        val keyIdx = currentKeyIndex.get().toByte()

        val spec = GCMParameterSpec(128, iv)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), spec)
        val ciphertext = cipher.doFinal(frameData)

        val out = ByteBuffer.allocate(1 + iv.size + ciphertext.size)
        out.put(keyIdx)
        out.put(iv)
        out.put(ciphertext)
        return out.array()
    }

    /**
     * Decrypts media frame payload using AES-256-GCM, testing active key first,
     * and falling back to previous key if within the 3-second overlap window.
     */
    fun decryptFrame(payload: ByteArray): ByteArray? {
        if (payload.size <= 1 + 12 + 16) return null
        val buffer = ByteBuffer.wrap(payload)
        val packetKeyIdx = buffer.get().toInt() and 0xFF
        val iv = ByteArray(12).also { buffer.get(it) }
        val ciphertext = ByteArray(buffer.remaining()).also { buffer.get(it) }

        val (curKey, prevKey, prevExpiry) = synchronized(this) {
            Triple(activeKey, previousKey, previousKeyExpiryTimestamp)
        }

        // Try active key
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(curKey, "AES"), GCMParameterSpec(128, iv))
            return cipher.doFinal(ciphertext)
        } catch (_: Exception) {}

        // Fallback to previous key if within overlap window
        if (prevKey != null && System.currentTimeMillis() <= prevExpiry) {
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(prevKey, "AES"), GCMParameterSpec(128, iv))
                return cipher.doFinal(ciphertext)
            } catch (_: Exception) {}
        }

        return null
    }
}
