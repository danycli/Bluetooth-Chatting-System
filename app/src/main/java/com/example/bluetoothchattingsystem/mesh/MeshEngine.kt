package com.example.bluetoothchattingsystem.mesh

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/** Someone reachable right now. [hops] is 1 when connected directly. */
data class MeshPeer(val keys: PeerKeys, val profile: Profile, val hops: Int, val linkId: String?) {
    val peerId: String get() = keys.peerId
}

/** A sealed packet waiting for its recipient. Either ours, or carried for somebody else. */
class CourierEntry(
    val key: String,
    val src: String,
    val dst: String,
    val payload: ByteArray,
    val createdAt: Long,
    val own: Boolean
)

interface CourierStore {
    suspend fun loadAll(): List<CourierEntry>
    suspend fun put(entry: CourierEntry)
    suspend fun remove(keys: List<String>)
}

/** Allows a burst, then a steady trickle. */
class Budget(private val perSecond: Double, private val burst: Int) {
    private var tokens = burst.toDouble()
    private var last = 0L

    fun take(now: Long): Boolean {
        if (last != 0L) tokens = minOf(burst.toDouble(), tokens + (now - last) * perSecond / 1000.0)
        last = now
        if (tokens < 1) return false
        tokens -= 1
        return true
    }
}

interface MeshListener {
    /** A private message arrived. Return true once it is safely stored: only then is it confirmed to the sender. */
    suspend fun onContent(from: PeerKeys, content: Content): Boolean
    suspend fun onDelivered(contentId: String)
    suspend fun onExpired(contentId: String) {}
    suspend fun onRoomPost(from: PeerKeys, content: Content) {}
    suspend fun onChunk(from: String, piece: StreamPiece) {}
    fun onLive(from: String, piece: StreamPiece) {}
    /** Someone came into reach, or changed their name or picture. */
    suspend fun onPeerSeen(peer: MeshPeer) {}
    /** No route over the air. A bridge may take the packet over the internet. */
    fun onNoRoute(packet: Packet) {}
}

data class MeshStats(
    val links: Int = 0,
    val waiting: Int = 0,
    val carried: Int = 0,
    val relayed: Long = 0,
    val bytesIn: Long = 0,
    val bytesOut: Long = 0,
    val rejected: Long = 0
)

data class MeshConfig(
    val announceEveryMs: Long = 60_000,
    val peerExpiresMs: Long = 190_000,
    val handshakeTimeoutMs: Long = 25_000,
    val silentLinkMs: Long = 170_000,
    val askAfterMs: Long = 30_000,
    val answerWithinMs: Long = 10_000,
    val crossedCallsMs: Long = 10_000,
    val tickMs: Long = 4_000,
    val firstRetryMs: Long = 12_000,
    val maxRetryMs: Long = 120_000,
    val ownExpiryMs: Long = 7L * 24 * 3600 * 1000,
    val carriedExpiryMs: Long = 24L * 3600 * 1000,
    val maxCarried: Int = 300,
    val maxCarriedPerSource: Int = 40,
    val maxCarriedPayload: Int = 20 * 1024,
    val roomHistoryMs: Long = 30 * 60_000,
    val roomHistorySize: Int = 40,
    val relayJitterMs: Long = 40,
    val maxNodes: Int = 500
)

/**
 * The mesh. Every connected device gets an encrypted link; packets hop across links towards their
 * recipient; anything that cannot be delivered now is kept, handed to passers-by, and tried again.
 *
 * All state lives on [scope], whose dispatcher must run one task at a time.
 */
class MeshEngine(
    private val identity: Identity,
    profile: Profile,
    private val store: CourierStore,
    private val listener: MeshListener,
    private val scope: CoroutineScope,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val ticks: () -> Long = { System.nanoTime() / 1_000_000 },
    private val config: MeshConfig = MeshConfig(),
    private val log: (String) -> Unit = {}
) : LinkEvents {

    val myId: String get() = identity.peerId

    private val _peers = MutableStateFlow<Map<String, MeshPeer>>(emptyMap())
    val peers: StateFlow<Map<String, MeshPeer>> = _peers.asStateFlow()

    private val _stats = MutableStateFlow(MeshStats())
    val stats: StateFlow<MeshStats> = _stats.asStateFlow()

    private var profile = profile
    private var blocked: Set<String> = emptySet()
    private val events = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val links = LinkedHashMap<String, LinkState>()
    private val nodes = HashMap<String, Node>()
    private val seen = SeenCache()
    private val waiting = LinkedHashMap<String, Waiting>()
    private val roomHistory = ArrayDeque<Pair<Long, Packet>>()
    private var lastAnnounce = Long.MIN_VALUE / 2
    private var relayed = 0L
    private var bytesIn = 0L
    private var bytesOut = 0L
    private var rejected = 0L

    private class Outgoing(val packet: Packet, val onSent: (() -> Unit)? = null)
    private class Route(val hops: Int, val heard: Long)

    private inner class LinkState(val link: Link) {
        val handshake = NoiseHandshake.link(link.dialed, identity.agreement)
        val reader = SegmentReader()
        val writer = SegmentWriter()
        val raw = ArrayDeque<ByteArray>()
        val urgent = ArrayDeque<Outgoing>()
        val bulk = ArrayDeque<Outgoing>()
        val wake = Channel<Unit>(Channel.CONFLATED)
        var tx: LinkCipher? = null
        var rx: LinkCipher? = null
        var peer: PeerKeys? = null
        var lastHeard = ticks()
        var readyAt = 0L
        var askedAt = -1L
        /** Versions without this signal stay silent, which must not count against them. */
        var answersPings = false
        var closed = false
        var job: Job? = null
        val broadcastBudget = Budget(perSecond = 20.0, burst = 80)
        /** How many people we have not heard of before this link may introduce. */
        val newcomers = Budget(perSecond = 0.5, burst = 100)
        val ready: Boolean get() = peer != null && !closed

        fun enqueue(packet: Packet, onSent: (() -> Unit)? = null): Boolean {
            if (closed) return false
            when (packet.type) {
                PacketType.CHUNK -> {
                    if (bulk.size >= MAX_BULK) return false
                    bulk.addLast(Outgoing(packet, onSent))
                }
                PacketType.LIVE -> {
                    // Late audio is worse than missing audio.
                    if (urgent.count { it.packet.type == PacketType.LIVE } >= MAX_LIVE) {
                        urgent.remove(urgent.first { it.packet.type == PacketType.LIVE })
                    }
                    urgent.addLast(Outgoing(packet, onSent))
                }
                else -> {
                    if (urgent.size >= MAX_URGENT) return false
                    urgent.addLast(Outgoing(packet, onSent))
                }
            }
            wake.trySend(Unit)
            return true
        }
    }

    private class Node(var keys: PeerKeys, var profile: Profile) {
        /** By their clock, to tell a newer announcement from an older one. */
        var announcedAt = 0L
        /** By ours, to forget them in time. */
        var heardAt = 0L
        var announcement: Packet? = null
        val routes = HashMap<String, Route>()
        var wasReachable = false
    }

    private class Waiting(val entry: CourierEntry) {
        var attempts = 0
        var nextAttempt = 0L
        val sprayedTo = HashSet<String>()
        var bridged = false
        /** The link of the last attempt, and when this message first went out on it. */
        var via: LinkState? = null
        var viaSince = 0L
    }

    private var main: Job? = null

    fun start() {
        if (main != null) return
        main = scope.launch {
            // Something sent while this loads is stored already, and must keep what it knows about its attempts.
            store.loadAll().forEach { waiting.getOrPut(it.key) { Waiting(it) } }
            publish()
            launch {
                while (isActive) {
                    delay(config.tickMs)
                    events.trySend { tick() }
                }
            }
            for (event in events) {
                try {
                    event()
                } catch (e: WireException) {
                    rejected++
                    log("dropped malformed data: ${e.message}")
                } catch (e: CryptoException) {
                    rejected++
                    log("dropped unauthentic data: ${e.message}")
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // One failed event, such as a full disk, must not take the whole mesh down.
                    log("event failed: $e")
                }
            }
        }
    }

    // region Calls from the app

    private suspend fun <T> confined(block: suspend () -> T): T {
        // Keep our single-threaded dispatcher but let the caller's cancellation apply.
        val context = scope.coroutineContext.minusKey(Job)
        return withContext(context) { block() }
    }

    suspend fun setProfile(value: Profile) = confined {
        profile = value
        announce()
    }

    suspend fun setBlocked(ids: Set<String>) = confined { blocked = ids }

    /** Sends privately. Reliable content is stored first and retried until confirmed. */
    suspend fun send(to: PeerKeys, content: Content) {
        val sealed = withContext(kotlinx.coroutines.Dispatchers.Default) {
            NoiseHandshake.sealTo(to, identity, content.encode())
        }
        confined {
            require(sealed.size <= Packet.MAX_PAYLOAD) { "message too large" }
            if (content.body.reliable) {
                val entry = CourierEntry(content.id, myId, to.peerId, sealed, wallClock(), own = true)
                store.put(entry)
                val item = Waiting(entry)
                waiting[entry.key] = item
                attempt(item)
            } else {
                sendOnce(to.peerId, sealed)
            }
            publish()
        }
    }

    /** Forget a message that has not been delivered yet. */
    suspend fun cancel(contentId: String) = confined {
        if (waiting.remove(contentId) != null) store.remove(listOf(contentId))
        publish()
    }

    suspend fun retryNow(contentId: String) = confined {
        waiting[contentId]?.let { it.sprayedTo.clear(); it.bridged = false; attempt(it) }
    }

    /** Hands our undelivered mail to the bridge once more: a relay may have lost it, or was off the first time. */
    suspend fun offerAgain() = confined {
        waiting.values.filter { it.entry.own }.forEach { it.bridged = false; attempt(it) }
    }

    suspend fun isWaiting(contentId: String): Boolean = confined { contentId in waiting }

    suspend fun postToRoom(content: Content): Packet = confined {
        val packet = PublicPost.create(identity, content)
        seen.add(packet.id, ticks())
        remember(packet)
        flood(packet, except = null)
        packet
    }

    /** False when there is no route or the queue is full: wait a little and offer it again. */
    suspend fun offerChunk(to: String, piece: StreamPiece): Boolean = confined {
        val packet = Packet(PacketType.CHUNK, Packet.newId(), myId, to, piece.encode())
        seen.add(packet.id, ticks())
        nextLink(to)?.enqueue(packet) ?: false
    }

    suspend fun sendLive(to: String, piece: StreamPiece): Boolean = confined {
        val packet = Packet(PacketType.LIVE, Packet.newId(), myId, to, piece.encode())
        seen.add(packet.id, ticks())
        nextLink(to)?.enqueue(packet) ?: false
    }

    /** A packet that arrived over the internet bridge instead of over the air. */
    fun inject(packet: Packet) {
        events.trySend { receive(packet, from = null) }
    }

    /** People who exist only on this phone. Nothing addressed to them is handed to anyone else. */
    @Volatile var localPeers: Set<String> = emptySet()

    /** People who matter here. When too many strangers are around, these are not the ones to be forgotten. */
    @Volatile var known: Set<String> = emptySet()

    /** Newcomers are told what was said recently. Call this when that should not be passed on. */
    suspend fun forgetRoom() = confined { roomHistory.clear() }

    /** Drops every link and every waiting message. */
    suspend fun clear() = confined {
        store.remove(waiting.keys.toList())
        waiting.clear()
        roomHistory.clear()
        nodes.clear()
        links.values.toList().forEach { drop(it, "cleared") }
        publish()
    }

    // endregion
    // region Links

    override fun onLinkUp(link: Link) {
        events.trySend {
            val state = LinkState(link)
            links[link.id] = state
            if (state.handshake.isMyTurn) sendHandshake(state)
            state.job = scope.launch { pump(state) }
            scope.launch {
                delay(config.handshakeTimeoutMs)
                if (!state.ready && !state.closed) drop(state, "handshake timed out")
            }
        }
    }

    override fun onSegment(link: Link, segment: ByteArray) {
        events.trySend {
            val state = links[link.id] ?: return@trySend
            state.lastHeard = ticks()
            bytesIn += segment.size
            val frame = state.reader.accept(segment) ?: return@trySend
            onFrame(state, frame)
        }
    }

    override fun onLinkDown(link: Link) {
        events.trySend { links[link.id]?.takeIf { it.link === link }?.let { drop(it, "disconnected") } }
    }

    private fun drop(state: LinkState, reason: String) {
        if (state.closed) return
        log("link ${state.link.id} closed: $reason")
        state.closed = true
        links.remove(state.link.id)
        state.job?.cancel()
        state.link.close()
        nodes.values.forEach { it.routes.remove(state.link.id) }
        // Whatever this link still owed may have another way out.
        (state.urgent + state.bulk).forEach { out ->
            if (out.packet.dst != Packet.EVERYONE && out.packet.type != PacketType.LIVE) {
                nextLink(out.packet.dst)?.enqueue(out.packet, out.onSent)
            }
        }
        state.urgent.clear()
        state.bulk.clear()
        publish()
    }

    private suspend fun pump(state: LinkState) {
        while (true) {
            var onSent: (() -> Unit)? = null
            val frame: ByteArray = when {
                state.raw.isNotEmpty() -> state.raw.removeFirst()
                state.tx != null && (state.urgent.isNotEmpty() || state.bulk.isNotEmpty()) -> {
                    val out = state.urgent.removeFirstOrNull() ?: state.bulk.removeFirst()
                    onSent = out.onSent
                    byteArrayOf(FRAME_PACKET) + state.tx!!.encrypt(out.packet.encode())
                }
                else -> {
                    state.wake.receive()
                    continue
                }
            }
            for (segment in state.writer.split(frame, state.link.maxSegment)) {
                val ok = withTimeoutOrNull(WRITE_TIMEOUT_MS) { state.link.write(segment) } ?: false
                if (!ok) {
                    drop(state, "write failed")
                    return
                }
                bytesOut += segment.size
            }
            onSent?.invoke()
        }
    }

    private fun sendHandshake(state: LinkState) {
        val hello = if (state.handshake.remoteStatic == null && state.link.dialed) ByteArray(0) else {
            WireWriter().raw(identity.keys.signing).also { profile.write(it) }.toByteArray()
        }
        state.raw.addLast(byteArrayOf(FRAME_HANDSHAKE) + state.handshake.write(hello))
        state.wake.trySend(Unit)
    }

    private suspend fun onFrame(state: LinkState, frame: ByteArray) {
        if (frame.isEmpty()) return
        val body = frame.copyOfRange(1, frame.size)
        when (frame[0]) {
            FRAME_HANDSHAKE -> {
                if (state.handshake.isComplete || state.handshake.isMyTurn) return
                try {
                    val hello = state.handshake.read(body)
                    if (state.handshake.isMyTurn) sendHandshake(state)
                    if (state.handshake.isComplete) establish(state, hello)
                } catch (e: Exception) {
                    drop(state, "handshake failed: ${e.message}")
                }
            }
            FRAME_PING -> {
                state.raw.addLast(byteArrayOf(FRAME_PONG))
                state.wake.trySend(Unit)
            }
            FRAME_PONG -> state.answersPings = true
            FRAME_PACKET -> {
                val rx = state.rx ?: return
                receive(Packet.decode(rx.decrypt(body)), state)
            }
        }
    }

    private suspend fun establish(state: LinkState, hello: ByteArray) {
        val input = WireReader(hello)
        val keys = PeerKeys(state.handshake.remoteStatic!!, input.raw(32))
        val theirProfile = Profile.read(input)
        if (keys.peerId == myId) return drop(state, "connected to ourselves")
        val (tx, rx) = state.handshake.split()
        state.tx = LinkCipher(tx)
        state.rx = LinkCipher(rx)
        state.peer = keys
        state.readyAt = ticks()
        log("link ${state.link.id} secured with ${keys.peerId}")

        // Both phones may have dialed at once. Each keeps the link opened by the lower id, so both keep the same one.
        val twin = links.values.firstOrNull { it !== state && it.ready && it.peer == keys }
        if (twin != null) {
            val loser = when {
                // Two calls crossing happens within seconds. A later one means the other side lost the old link,
                // for example because its app was restarted, while Bluetooth here still reports it as connected.
                ticks() - twin.readyAt > config.crossedCallsMs -> twin
                twin.link.dialed == state.link.dialed -> twin
                (myId < keys.peerId) == state.link.dialed -> twin
                else -> state
            }
            drop(loser, "duplicate link")
            if (loser === state) return
        }

        makeRoomFor(keys.peerId)
        val node = nodes.getOrPut(keys.peerId) { Node(keys, theirProfile) }
        node.profile = theirProfile
        node.heardAt = ticks()
        state.enqueue(newAnnouncement())
        state.raw.addLast(byteArrayOf(FRAME_PING))
        // Tell the newcomer who else is around and what was said recently, so it does not wait for the next round.
        nodes.values.forEach { other ->
            val packet = other.announcement
            if (other !== node && packet != null && nextLink(other.keys.peerId) != null && packet.ttl > 1) {
                state.enqueue(packet.relayed())
            }
        }
        val cutoff = ticks() - config.roomHistoryMs
        roomHistory.filter { it.first > cutoff }.forEach { (_, packet) -> state.enqueue(packet) }
        publish()
        waiting.values.toList().forEach { attempt(it) }
    }

    // endregion
    // region Packets

    private suspend fun receive(packet: Packet, from: LinkState?) {
        if (packet.src == myId) return
        val fresh = seen.add(packet.id, ticks())
        if (!fresh) {
            // A second copy is still useful: it proves another way to reach the announcer.
            if (packet.type == PacketType.ANNOUNCE && from != null) {
                nodes[packet.src]?.takeIf { it.announcement?.id == packet.id }?.let { noteRoute(it, packet, from) }
            }
            return
        }
        when (packet.type) {
            PacketType.ANNOUNCE -> {
                if (from?.broadcastBudget?.take(ticks()) == false || packet.payload.size > Announcement.MAX_PAYLOAD) return
                onAnnounce(packet, from)
            }
            PacketType.PUBLIC -> {
                if (from?.broadcastBudget?.take(ticks()) == false || packet.payload.size > PublicPost.MAX_PAYLOAD) return
                val (author, content) = PublicPost.open(packet)
                if (content.body !is Body.RoomText) return
                remember(packet)
                relayToAll(packet, from)
                if (author.peerId !in blocked) listener.onRoomPost(author, content)
            }
            PacketType.SEALED ->
                if (packet.dst == myId) onSealed(packet) else passOn(packet, from)
            PacketType.CHUNK ->
                if (packet.dst != myId) passOn(packet, from)
                else if (packet.src !in blocked) listener.onChunk(packet.src, StreamPiece.decode(packet.payload))
            PacketType.LIVE ->
                if (packet.dst != myId) passOn(packet, from)
                else if (packet.src !in blocked) listener.onLive(packet.src, StreamPiece.decode(packet.payload))
        }
    }

    private suspend fun onAnnounce(packet: Packet, from: LinkState?) {
        if (from == null) return // Being online somewhere is not being nearby.
        val direct = from.peer?.peerId == packet.src
        val stranger = !direct && packet.src !in nodes && packet.src !in known
        if (stranger && !from.newcomers.take(ticks())) return
        val news = Announcement.open(packet)
        if (!makeRoomFor(packet.src) && !direct) return
        val node = nodes.getOrPut(packet.src) { Node(news.keys, news.profile) }
        // An old recording must not bring back someone who is gone or undo a new name.
        // Straight from its owner it is always current, even if their clock was set back.
        if (news.sentAt < node.announcedAt && from.peer != news.keys) return
        node.announcedAt = news.sentAt
        node.profile = news.profile
        node.announcement = packet
        noteRoute(node, packet, from)
        publish()
        relayToAll(packet, from)
    }

    /** False when everyone we remember matters more than one more stranger. */
    private fun makeRoomFor(peerId: String): Boolean {
        if (peerId in nodes || nodes.size < config.maxNodes) return true
        val linked = links.values.mapNotNullTo(HashSet()) { it.peer?.peerId }
        val oldest = nodes.entries.filter { it.key !in known && it.key !in linked }.minByOrNull { it.value.heardAt } ?: return false
        nodes.remove(oldest.key)
        return true
    }

    private fun noteRoute(node: Node, packet: Packet, from: LinkState) {
        node.heardAt = ticks()
        val hops = Packet.MAX_TTL - packet.ttl + 1
        node.routes[from.link.id] = Route(hops.coerceAtLeast(1), ticks())
    }

    private suspend fun onSealed(packet: Packet) {
        val (sender, plain) = NoiseHandshake.openSealed(identity, packet.payload)
        val content = Content.decode(plain)
        if (sender.peerId in blocked) return
        val body = content.body
        if (body is Body.Ack) {
            val item = waiting[body.target] ?: return
            if (!item.entry.own || item.entry.dst != sender.peerId) return
            waiting.remove(body.target)
            store.remove(listOf(body.target))
            listener.onDelivered(body.target)
            publish()
            return
        }
        val stored = listener.onContent(sender, content)
        if (stored && body.reliable) {
            val ack = Content.new(Body.Ack(content.id), wallClock())
            sendOnce(sender.peerId, NoiseHandshake.sealTo(sender, identity, ack.encode()))
        }
    }

    /** We are only a stop on the way. */
    private suspend fun passOn(packet: Packet, from: LinkState?) {
        val next = nextLink(packet.dst)
        if (next != null && next !== from) {
            if (packet.ttl > 1 || packet.carry) {
                relayed++
                next.enqueue(packet.copy(ttl = maxOf(packet.ttl - 1, 1), carry = false))
            }
            if (!packet.carry) return
        }
        if (packet.type != PacketType.SEALED) return
        if (packet.carry) keepFor(packet) else relayToAll(packet, from)
    }

    private suspend fun keepFor(packet: Packet) {
        if (packet.payload.size > config.maxCarriedPayload || packet.src in blocked) return
        val key = "c" + Crypto.sha256(packet.payload).copyOf(12).toHex()
        if (key in waiting) return
        val carried = waiting.values.filter { !it.entry.own }
        if (carried.count { it.entry.src == packet.src } >= config.maxCarriedPerSource) return
        if (carried.size >= config.maxCarried) {
            val oldest = carried.minBy { it.entry.createdAt }.entry.key
            waiting.remove(oldest)
            store.remove(listOf(oldest))
        }
        val entry = CourierEntry(key, packet.src, packet.dst, packet.payload, wallClock(), own = false)
        store.put(entry)
        val item = Waiting(entry)
        waiting[key] = item
        attempt(item)
        publish()
    }

    private fun relayToAll(packet: Packet, from: LinkState?) {
        if (packet.ttl <= 1) return
        val next = packet.relayed()
        if (links.values.none { it.ready && it !== from }) return
        relayed++
        scope.launch {
            // A short random wait keeps neighbours from all repeating the packet in the same instant.
            if (config.relayJitterMs > 0) delay(Random.nextLong(config.relayJitterMs))
            flood(next, from)
        }
    }

    private fun flood(packet: Packet, except: LinkState?): Int =
        links.values.toList().count { it.ready && it !== except && it.peer?.peerId != packet.src && it.enqueue(packet) }

    private fun nextLink(peerId: String): LinkState? {
        links.values.firstOrNull { it.ready && it.peer?.peerId == peerId }?.let { return it }
        val node = nodes[peerId] ?: return null
        val oldest = ticks() - config.peerExpiresMs
        return node.routes.entries
            .filter { it.value.heard > oldest && links[it.key]?.ready == true }
            .minByOrNull { it.value.hops }
            ?.let { links[it.key] }
    }

    private fun sealedPacket(dst: String, src: String, payload: ByteArray, carry: Boolean): Packet {
        val packet = Packet(PacketType.SEALED, Packet.newId(), src, dst, payload, carry = carry)
        seen.add(packet.id, ticks())
        return packet
    }

    private fun sendOnce(dst: String, sealed: ByteArray) {
        val next = nextLink(dst)
        if (next != null) {
            next.enqueue(sealedPacket(dst, myId, sealed, carry = false))
        } else {
            val packet = sealedPacket(dst, myId, sealed, carry = true)
            flood(packet, except = null)
            listener.onNoRoute(packet)
        }
    }

    private fun attempt(item: Waiting) {
        val entry = item.entry
        val next = nextLink(entry.dst)
        if (next != null) {
            if (ticks() < item.nextAttempt) return
            val direct = next.peer?.peerId == entry.dst
            if (next !== item.via) {
                item.via = next
                item.viaSince = ticks()
            } else if (direct && entry.own && next.lastHeard < item.viaSince) {
                probe(next)
            }
            val finish: (() -> Unit)? = if (entry.own || (!direct && item.attempts < 2)) null else {
                // Carried mail is done once handed to its owner; the original sender still waits for the receipt.
                { waiting.remove(entry.key); scope.launch { store.remove(listOf(entry.key)); publish() } }
            }
            next.enqueue(sealedPacket(entry.dst, entry.src, entry.payload, carry = false), finish)
            item.attempts++
            item.nextAttempt = ticks() +
                (config.firstRetryMs shl (item.attempts - 1).coerceAtMost(6)).coerceAtMost(config.maxRetryMs)
        }
        val stuck = next == null || (entry.own && item.attempts > 2)
        if (!stuck || entry.dst in localPeers) return
        if (entry.own) {
            links.values.toList().forEach { link ->
                val id = link.peer?.peerId
                if (link.ready && id != null && id != entry.dst && id !in item.sprayedTo) {
                    if (link.enqueue(sealedPacket(entry.dst, entry.src, entry.payload, carry = true))) item.sprayedTo += id
                }
            }
        }
        if (!item.bridged) {
            item.bridged = true
            listener.onNoRoute(sealedPacket(entry.dst, entry.src, entry.payload, carry = false))
        }
    }

    // endregion
    // region Housekeeping

    /**
     * Bluetooth can stay connected after the app at the other end was killed. A running app answers this
     * right away; without an answer the link is dropped, so that a new one can be made.
     */
    private fun probe(state: LinkState) {
        if (state.askedAt > state.lastHeard) return
        state.askedAt = ticks()
        state.raw.addLast(byteArrayOf(FRAME_PING))
        state.wake.trySend(Unit)
    }

    private suspend fun tick() {
        val now = ticks()
        links.values.filter { it.ready }.forEach { link ->
            val quiet = now - link.lastHeard
            when {
                quiet > config.silentLinkMs -> drop(link, "went silent")
                link.answersPings && link.askedAt > link.lastHeard && now - link.askedAt > config.answerWithinMs -> drop(link, "no answer")
                quiet > config.askAfterMs -> probe(link)
            }
        }
        if (now - lastAnnounce >= config.announceEveryMs && links.values.any { it.ready }) announce()

        val wall = wallClock()
        val expired = waiting.values.map { it.entry }.filter {
            wall - it.createdAt > if (it.own) config.ownExpiryMs else config.carriedExpiryMs
        }
        if (expired.isNotEmpty()) {
            expired.forEach { waiting.remove(it.key) }
            store.remove(expired.map { it.key })
            expired.filter { it.own }.forEach { listener.onExpired(it.key) }
        }
        nodes.values.removeAll { node ->
            node.routes.values.removeAll { now - it.heard > config.peerExpiresMs }
            now - node.heardAt > 24 * 3600_000L && nextLink(node.keys.peerId) == null
        }
        waiting.values.toList().forEach { attempt(it) }
        publish()
    }

    private fun newAnnouncement(): Packet =
        Announcement.create(identity, profile, wallClock()).also { seen.add(it.id, ticks()) }

    private fun announce() {
        lastAnnounce = ticks()
        flood(newAnnouncement(), except = null)
    }

    private fun remember(packet: Packet) {
        roomHistory.addLast(ticks() to packet)
        while (roomHistory.size > config.roomHistorySize) roomHistory.removeFirst()
    }

    private fun publish() {
        val oldest = ticks() - config.peerExpiresMs
        val current = HashMap<String, MeshPeer>()
        for (node in nodes.values) {
            val next = nextLink(node.keys.peerId)
            val direct = next?.peer == node.keys
            val hops = when {
                next == null -> null
                direct -> 1
                else -> node.routes.filterValues { it.heard > oldest }[next.link.id]?.hops?.coerceAtLeast(2)
            }
            val arrived = hops != null && !node.wasReachable
            node.wasReachable = hops != null
            if (hops == null) continue
            val peer = MeshPeer(node.keys, node.profile, hops, if (direct) next.link.id else null)
            current[peer.peerId] = peer
            val before = _peers.value[peer.peerId]
            if (arrived || before?.profile != peer.profile) {
                events.trySend {
                    listener.onPeerSeen(peer)
                    if (arrived) waiting.values.filter { it.entry.dst == peer.peerId }.forEach {
                        // On a direct link it was already sent when the link came up.
                        val next = nextLink(peer.peerId)
                        if (next !== it.via || next?.peer?.peerId != peer.peerId) it.nextAttempt = 0
                        attempt(it)
                    }
                }
            }
        }
        _peers.value = current
        _stats.value = MeshStats(
            links = links.values.count { it.ready },
            waiting = waiting.values.count { it.entry.own },
            carried = waiting.values.count { !it.entry.own },
            relayed = relayed, bytesIn = bytesIn, bytesOut = bytesOut, rejected = rejected
        )
    }

    // endregion

    private class SeenCache {
        private val ids = LinkedHashMap<String, Long>()

        fun add(id: String, now: Long): Boolean {
            if (ids.containsKey(id)) return false
            ids[id] = now
            val eldest = ids.entries.iterator()
            while (ids.size > MAX && eldest.hasNext()) {
                eldest.next()
                eldest.remove()
            }
            return true
        }

        private companion object { const val MAX = 6000 }
    }

    private companion object {
        const val FRAME_HANDSHAKE: Byte = 0
        const val FRAME_PACKET: Byte = 1
        const val FRAME_PING: Byte = 3
        const val FRAME_PONG: Byte = 4
        const val MAX_BULK = 48
        const val MAX_URGENT = 400
        const val MAX_LIVE = 12
        const val WRITE_TIMEOUT_MS = 15_000L
    }
}
