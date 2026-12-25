package com.example.bluetoothchattingsystem.mesh

/** A device seen by the scanner. [peerId] is unknown when its advertisement carried no identity. */
data class Sighting(val address: String, val peerId: String?, val rssi: Int)

/**
 * Decides which nearby device to dial next. Two phones that see each other must not both dial, so
 * the lower id goes first and the other steps in only if nothing has happened after a while.
 */
class ConnectPolicy(private val myId: String, private val maxLinks: Int = 6) {
    private class Candidate(var address: String, var peerId: String?, var rssi: Int, val firstSeen: Long) {
        var lastSeen = firstSeen
        var failures = 0
        var notBefore = 0L
    }

    private val candidates = HashMap<String, Candidate>()

    fun onSighting(sighting: Sighting, now: Long) {
        if (sighting.peerId == myId) return
        val key = sighting.peerId ?: sighting.address
        val known = candidates[key]
        if (known == null || now - known.lastSeen > FORGET_MS) {
            candidates[key] = Candidate(sighting.address, sighting.peerId, sighting.rssi, now)
        } else {
            known.address = sighting.address
            known.rssi = sighting.rssi
            known.lastSeen = now
        }
    }

    fun next(now: Long, linkedPeers: Set<String>, linkedAddresses: Set<String>, linkCount: Int): Sighting? {
        candidates.values.removeAll { now - it.lastSeen > FORGET_MS }
        if (linkCount >= maxLinks) return null
        return candidates.values
            .filter { c ->
                now - c.lastSeen < FRESH_MS && now >= c.notBefore &&
                    c.address !in linkedAddresses && (c.peerId == null || c.peerId !in linkedPeers) &&
                    (c.peerId.let { it == null || myId < it } || now - c.firstSeen >= YIELD_MS)
            }
            .maxByOrNull { it.rssi - 15 * it.failures }
            ?.let { Sighting(it.address, it.peerId, it.rssi) }
    }

    fun onFailed(sighting: Sighting, now: Long) {
        val c = candidates[sighting.peerId ?: sighting.address] ?: return
        c.failures++
        c.notBefore = now + (RETRY_MS shl (c.failures - 1).coerceAtMost(5)).coerceAtMost(MAX_RETRY_MS)
    }

    /** After a link ends, both sides start over: the lower id dials first again. */
    fun onLinkEnded(sighting: Sighting, now: Long) {
        val key = sighting.peerId ?: sighting.address
        val old = candidates.remove(key) ?: return
        candidates[key] = Candidate(old.address, old.peerId, old.rssi, now).also {
            // Not seen just now: it may be gone, or back under a new address.
            it.lastSeen = old.lastSeen
            it.failures = old.failures
            it.notBefore = now + 1_000
        }
    }

    /** An address without an advertised identity turned out to belong to someone we already reach. */
    fun postpone(address: String, now: Long, millis: Long) {
        candidates.values.filter { it.address == address }.forEach { it.notBefore = now + millis }
    }

    fun onConnected(sighting: Sighting) {
        candidates[sighting.peerId ?: sighting.address]?.failures = 0
    }

    companion object {
        const val YIELD_MS = 12_000L
        const val FRESH_MS = 20_000L
        const val FORGET_MS = 120_000L
        const val RETRY_MS = 1_000L
        const val MAX_RETRY_MS = 60_000L
    }
}
