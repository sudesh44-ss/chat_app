package com.nexa.app.core.group.nexa

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.zip.Deflater
import java.util.zip.Inflater

data class GroupSosBeacon(
    val groupId: String,
    val senderNxId: String,
    val latitude: Double,
    val longitude: Double,
    val batteryPercent: Int,
    val createdAtEpochMs: Long,
    val note: String = ""
)

enum class SosTransport { INTERNET, NEARBY_MESH, QUEUED }

/**
 * Compressed, offline-capable SOS beacon. Coordinates are quantised to ~1 m
 * (1e-5 degrees), deflated, and hex encoded so the payload can travel over an SMS,
 * a WebSocket or a Bluetooth mesh frame without any binary envelope assumptions.
 */
object GroupSosBeaconCodec {

    const val LOW_BATTERY_PERCENT = 5
    private const val MAGIC = 0x4E585331 // "NXS1"
    private const val MAX_NOTE_LENGTH = 120
    private const val MAX_ENCODED_LENGTH = 1_024
    private const val COORD_SCALE = 100_000.0

    fun isLowBattery(batteryPercent: Int): Boolean = batteryPercent < LOW_BATTERY_PERCENT

    fun encode(beacon: GroupSosBeacon): String {
        require(beacon.groupId.isNotBlank()) { "groupId is required" }
        require(beacon.senderNxId.isNotBlank()) { "sender is required" }
        require(beacon.latitude in -90.0..90.0) { "invalid latitude" }
        require(beacon.longitude in -180.0..180.0) { "invalid longitude" }
        require(beacon.batteryPercent in 0..100) { "invalid battery percentage" }
        require(beacon.note.length <= MAX_NOTE_LENGTH) { "note is too long" }

        val raw = ByteArrayOutputStream()
        DataOutputStream(raw).use { out ->
            out.writeInt(MAGIC)
            out.writeByte(1) // version
            out.writeLong(beacon.createdAtEpochMs)
            out.writeInt((beacon.latitude * COORD_SCALE).toInt())
            out.writeInt((beacon.longitude * COORD_SCALE).toInt())
            out.writeByte(beacon.batteryPercent)
            out.writeUTF(beacon.senderNxId.take(64))
            out.writeUTF(beacon.groupId.take(96))
            out.writeUTF(beacon.note)
        }

        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        deflater.setInput(raw.toByteArray())
        deflater.finish()
        val compressed = ByteArray(raw.size() + 32)
        val compressedLength = deflater.deflate(compressed)
        deflater.end()

        return GroupNexaCrypto.toHex(compressed.copyOf(compressedLength))
    }

    fun decode(encoded: String): GroupSosBeacon? {
        if (encoded.isBlank() || encoded.length > MAX_ENCODED_LENGTH) return null
        return try {
            val compressed = hexToBytes(encoded) ?: return null
            val inflater = Inflater()
            inflater.setInput(compressed)
            val out = ByteArrayOutputStream(compressed.size * 4)
            val buffer = ByteArray(512)
            while (!inflater.finished()) {
                val read = inflater.inflate(buffer)
                if (read == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                    continue
                }
                out.write(buffer, 0, read)
                if (out.size() > 4_096) {
                    inflater.end()
                    return null
                }
            }
            val complete = inflater.finished()
            inflater.end()
            // A truncated deflate stream must never be accepted: its trailing Adler-32
            // checksum is the integrity proof for the compressed SOS payload.
            if (!complete) return null

            DataInputStream(ByteArrayInputStream(out.toByteArray())).use { input ->
                if (input.readInt() != MAGIC) return null
                if (input.readByte().toInt() != 1) return null
                val createdAt = input.readLong()
                val lat = input.readInt() / COORD_SCALE
                val lon = input.readInt() / COORD_SCALE
                val battery = input.readByte().toInt() and 0xFF
                val sender = input.readUTF()
                val groupId = input.readUTF()
                val note = input.readUTF()
                if (sender.isBlank() || groupId.isBlank()) return null
                if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
                if (battery !in 0..100) return null
                if (note.length > MAX_NOTE_LENGTH) return null
                GroupSosBeacon(groupId, sender, lat, lon, battery, createdAt, note)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun chooseTransport(hasInternet: Boolean, meshPeerCount: Int): SosTransport = when {
        hasInternet -> SosTransport.INTERNET
        meshPeerCount > 0 -> SosTransport.NEARBY_MESH
        else -> SosTransport.QUEUED
    }

    private fun hexToBytes(hex: String): ByteArray? {
        if (hex.length % 2 != 0) return null
        if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }
}
