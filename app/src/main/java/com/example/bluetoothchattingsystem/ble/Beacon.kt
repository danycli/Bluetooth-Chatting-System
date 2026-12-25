package com.example.bluetoothchattingsystem.ble

import com.example.bluetoothchattingsystem.mesh.Profile
import com.example.bluetoothchattingsystem.mesh.cleanName
import com.example.bluetoothchattingsystem.mesh.hexToBytes
import com.example.bluetoothchattingsystem.mesh.toHex
import com.example.bluetoothchattingsystem.mesh.truncateUtf8

/**
 * The few bytes a phone broadcasts so others can show a name before connecting. It is only a hint:
 * nothing is trusted until the encrypted handshake has proven who is on the other end.
 */
data class Beacon(val peerId: String, val profile: Profile) {
    fun encode(): ByteArray =
        byteArrayOf(VERSION) + peerId.hexToBytes() + profile.avatarId.toByte() +
            profile.name.truncateUtf8(MAX_NAME).toByteArray(Charsets.UTF_8)

    companion object {
        /** Company id reserved for testing and internal use, as the app has no registered one. */
        const val COMPANY_ID = 0xFFFF
        private const val VERSION: Byte = 2

        /** 31 bytes of scan response, minus 4 of header and 10 of fixed fields. */
        const val MAX_NAME = 17

        fun decode(bytes: ByteArray?): Beacon? {
            if (bytes == null || bytes.size < 10 || bytes[0] != VERSION) return null
            return Beacon(
                bytes.copyOfRange(1, 9).toHex(),
                Profile(String(bytes, 10, bytes.size - 10, Charsets.UTF_8).cleanName(), bytes[9].toInt() and 0xFF)
            )
        }
    }
}

/** A device heard on air. [distance] runs from 0 (touching) to 1 (edge of range). */
data class NearbyDevice(val address: String, val beacon: Beacon?, val rssi: Int, val lastSeen: Long) {
    val distance: Float get() = ((-rssi - 40) / 55f).coerceIn(0f, 1f)
}

enum class RadioState {
    ON,
    BLUETOOTH_OFF,
    NEEDS_PERMISSION,

    /** Android 11 and older refuse to scan while Location is switched off. */
    LOCATION_OFF,
    UNSUPPORTED,
    STOPPED
}
