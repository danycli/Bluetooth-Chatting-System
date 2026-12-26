package com.example.bluetoothchattingsystem.data

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.example.bluetoothchattingsystem.ble.Beacon
import com.example.bluetoothchattingsystem.ble.BleTransport
import com.example.bluetoothchattingsystem.bridge.MqttBridge
import com.example.bluetoothchattingsystem.bridge.BridgeState
import com.example.bluetoothchattingsystem.bridge.TorProxy
import com.example.bluetoothchattingsystem.data.local.AttachmentEntity
import com.example.bluetoothchattingsystem.data.local.ChatDatabase
import com.example.bluetoothchattingsystem.data.local.CourierRow
import com.example.bluetoothchattingsystem.data.local.MediaState
import com.example.bluetoothchattingsystem.data.local.MessageDao
import com.example.bluetoothchattingsystem.data.local.MessageEntity
import com.example.bluetoothchattingsystem.data.local.MessageKind
import com.example.bluetoothchattingsystem.data.local.MessageStatus
import com.example.bluetoothchattingsystem.data.local.PeerEntity
import com.example.bluetoothchattingsystem.data.local.RemovedRow
import com.example.bluetoothchattingsystem.data.local.RoomPostEntity
import com.example.bluetoothchattingsystem.demo.DemoMesh
import com.example.bluetoothchattingsystem.media.FastStream
import com.example.bluetoothchattingsystem.media.JitterBuffer
import com.example.bluetoothchattingsystem.media.LiveVoice
import com.example.bluetoothchattingsystem.media.MediaFiles
import com.example.bluetoothchattingsystem.media.TransferManager
import com.example.bluetoothchattingsystem.media.VoiceRecorder
import com.example.bluetoothchattingsystem.media.WifiDirect
import com.example.bluetoothchattingsystem.media.sha256
import com.example.bluetoothchattingsystem.mesh.Body
import com.example.bluetoothchattingsystem.mesh.Content
import com.example.bluetoothchattingsystem.mesh.ContentId
import com.example.bluetoothchattingsystem.mesh.CourierEntry
import com.example.bluetoothchattingsystem.mesh.CourierStore
import com.example.bluetoothchattingsystem.mesh.Crypto
import com.example.bluetoothchattingsystem.mesh.MediaInfo
import com.example.bluetoothchattingsystem.mesh.MediaKind
import com.example.bluetoothchattingsystem.mesh.MeshEngine
import com.example.bluetoothchattingsystem.mesh.MeshListener
import com.example.bluetoothchattingsystem.mesh.MeshPeer
import com.example.bluetoothchattingsystem.mesh.Packet
import com.example.bluetoothchattingsystem.mesh.PeerKeys
import com.example.bluetoothchattingsystem.mesh.PublicPost
import com.example.bluetoothchattingsystem.mesh.Profile
import com.example.bluetoothchattingsystem.mesh.StreamPiece
import com.example.bluetoothchattingsystem.mesh.truncateUtf8
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** Someone talking to us live, or us talking to them. */
data class LiveCall(val peerId: String, val outgoing: Boolean, val startedAt: Long)

/** The one place that connects the mesh, the database, files and the screens. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatRepository(private val app: Application, private val db: ChatDatabase, val settings: Settings) {
    private val messages = db.messageDao()
    private val people = db.peerDao()
    private val room = db.roomDao()
    private val identityStore = IdentityStore(app)
    val identity = identityStore.loadOrCreate()
    val myId: String get() = identity.peerId

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** One task at a time: the mesh and the transfers keep their state here. */
    private val meshScope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))

    val files = MediaFiles(app)
    val notifier = Notifier(app)
    private val wifi = WifiDirect(app)
    private val live = LiveVoice(app, scope)
    val tor = TorProxy(app, scope)

    private val listener = Listener()
    val engine = MeshEngine(identity, settings.now.profile, Courier(), listener, meshScope, log = { Log.d("Mesh", it) })
    val radio = BleTransport(
        app, myId, { Beacon(myId, settings.now.profile) }, engine,
        linkedPeers = { engine.peers.value.values.filter { it.linkId != null }.mapTo(HashSet()) { it.peerId } }
    )
    private val transfers = TransferManager(meshScope, TransferPort())
    val bridge = MqttBridge(myId, scope, ::bridgeEndpoint, engine::inject) { Log.d("Bridge", it) }
    private var demo: DemoMesh? = null

    val peers: StateFlow<Map<String, MeshPeer>> get() = engine.peers
    val chats = messages.chats()
    val unread: Flow<Int> = messages.unreadTotal().distinctUntilChanged()
    val known: Flow<List<PeerEntity>> = people.all()

    private val _call = MutableStateFlow<LiveCall?>(null)
    val call: StateFlow<LiveCall?> = _call.asStateFlow()
    private val _area = MutableStateFlow("")
    /** The geohash of the wider room we joined, or empty. */
    val area: StateFlow<String> = _area.asStateFlow()

    @Volatile private var openThread: String? = null
    @Volatile private var visible = false
    private val autoLoads = AutoLoads()
    private val sending = Mutex()

    fun start() {
        engine.start()
        scope.launch { engine.localPeers = DemoMesh.peerIds() }
        scope.launch {
            engine.setBlocked(people.blocked().toSet())
            messages.forgetRemoved(System.currentTimeMillis() - MessageDao.REMEMBER_MS)
            people.forgetStrangers(System.currentTimeMillis() - 30L * 24 * 3600 * 1000)
            messages.deleteOrphanAttachments()
            room.prune(System.currentTimeMillis() - 3L * 24 * 3600 * 1000)
        }
        scope.launch { people.chosen().distinctUntilChanged().collect { engine.known = it.toHashSet() } }
        scope.launch {
            var before = emptySet<String>()
            engine.peers.collect { now ->
                (before - now.keys).forEach { id -> people.find(id)?.let { people.put(it.copy(lastSeen = System.currentTimeMillis())) } }
                before = now.keys.toSet()
            }
        }
        scope.launch {
            settings.state.map { it.profile }.distinctUntilChanged().collect {
                engine.setProfile(it)
                radio.onProfileChanged()
            }
        }
        scope.launch {
            settings.state.map { it.onboarded to it.demo }.distinctUntilChanged().collect { (ready, practice) ->
                if (!ready) return@collect
                if (practice) {
                    radio.stop()
                    if (demo == null) demo = DemoMesh(engine).also { it.start() }
                } else {
                    demo?.stop()
                    if (demo != null) engine.forgetRoom()
                    demo = null
                    // Started by Android without a screen, for example to look for updates: stay quiet unless asked to stay reachable.
                    if (visible || settings.now.background) radio.start()
                }
            }
        }
        scope.launch {
            settings.state.map { (it.bridge && it.onboarded) to it.tor }.distinctUntilChanged().collect { (on, viaTor) ->
                bridge.stop()
                offeredAt = 0
                if (on && viaTor) tor.start() else tor.stop()
                if (on) bridge.start()
            }
        }
        scope.launch {
            // What was written while the relay was off or unreachable goes out now, and again now and then until it is confirmed.
            bridge.state.collectLatest { state ->
                while (state == BridgeState.ONLINE) {
                    val wait = offeredAt + OFFER_EVERY_MS - SystemClock.elapsedRealtime()
                    if (offeredAt != 0L && wait > 0) delay(wait)
                    offeredAt = SystemClock.elapsedRealtime()
                    engine.offerAgain()
                }
            }
        }
    }

    @Volatile private var offeredAt = 0L

    private suspend fun bridgeEndpoint(): String =
        if (settings.now.tor) "tcp://127.0.0.1:${tor.tunnelTo(MqttBridge.HOST, MqttBridge.TLS_PORT)}"
        else "ssl://${MqttBridge.HOST}:${MqttBridge.TLS_PORT}"

    fun setVisible(value: Boolean) {
        visible = value
        radio.setForeground(value)
        if (value) radio.refresh() else {
            stopTalking()
            endIncomingCall()
        }
        openThread?.takeIf { value }?.let { id ->
            notifier.clear(id)
            scope.launch { markRead(id) }
        }
    }

    // region Conversations

    fun thread(peerId: String, limit: Int) = messages.thread(peerId, limit)
    fun person(peerId: String) = people.watch(peerId)

    /** Tell the repository which chat is on screen, so it is marked read and does not notify. */
    fun openThread(peerId: String) {
        openThread = peerId
        notifier.clear(peerId)
        scope.launch {
            engine.peers.value[peerId]?.let { listener.ensurePerson(it.keys) }
            markRead(peerId)
        }
    }

    /** A chat may close after the next one has opened, which must stay open. */
    fun closeThread(peerId: String) {
        if (openThread == peerId) openThread = null
    }

    private suspend fun markRead(peerId: String) {
        val fresh = messages.unread(peerId, Content.MAX_READ_TARGETS)
        if (fresh.isEmpty()) return
        messages.markRead(peerId)
        val ids = fresh.map { it.id }.filterNot { it.startsWith(LEGACY) }
        if (settings.now.readReceipts && ids.isNotEmpty()) keysOf(peerId)?.let { engine.send(it, content(Body.Read(ids))) }
    }

    fun replyFromNotification(peerId: String, text: String, done: () -> Unit) {
        scope.launch {
            try {
                val sent = text.isNotBlank() && sendText(peerId, text)
                notifier.replied(peerId, if (sent) text.trim() else "Not sent. Open the chat to try again.", System.currentTimeMillis())
                if (sent) markRead(peerId)
            } finally {
                done()
            }
        }
    }

    fun readFromNotification(peerId: String, done: () -> Unit) {
        notifier.clear(peerId)
        scope.launch { try { markRead(peerId) } finally { done() } }
    }

    fun notificationDismissed(peerId: String) = notifier.dismissed(peerId)

    private suspend fun keysOf(peerId: String): PeerKeys? =
        engine.peers.value[peerId]?.keys ?: people.find(peerId)?.publicKey?.let { runCatching { PeerKeys.decode(it) }.getOrNull() }

    private fun content(body: Body) = Content.new(body, System.currentTimeMillis())

    /** False when this chat has no key to send to. */
    suspend fun sendText(peerId: String, text: String): Boolean = sending.withLock {
        val body = text.trim().truncateUtf8(Content.MAX_TEXT_BYTES)
        if (body.isEmpty()) return true
        val keys = keysOf(peerId) ?: return false
        val content = content(Body.Text(body))
        messages.insert(mine(content, peerId, MessageKind.TEXT, body))
        engine.send(keys, content)
        if (settings.now.sounds && visible) notifier.chime()
        true
    }

    private fun mine(content: Content, peerId: String, kind: MessageKind, body: String) = MessageEntity(
        content.id, peerId, true, kind, body, content.sentAt, content.sentAt, MessageStatus.WAITING, isRead = true
    )

    suspend fun edit(messageId: String, text: String) {
        val message = messages.find(messageId) ?: return
        val body = text.trim().truncateUtf8(Content.MAX_TEXT_BYTES)
        if (body.isEmpty() || body == message.body) return
        val now = System.currentTimeMillis()
        messages.edit(message.id, message.peerId, true, body, now)
        keysOf(message.peerId)?.let { engine.send(it, Content.new(Body.Edit(message.id, body), now)) }
    }

    suspend fun deleteForMe(message: MessageEntity) {
        stopTransfer(message.id)
        messages.attachment(message.id)?.let { files.delete(it.path) }
        messages.removeForGood(message.id, System.currentTimeMillis())
    }

    suspend fun deleteForEveryone(message: MessageEntity) {
        if (!message.outgoing) return
        engine.cancel(message.id)
        dropMedia(message.id)
        messages.retract(message.id, message.peerId, true)
        keysOf(message.peerId)?.let { engine.send(it, content(Body.Delete(message.id))) }
    }

    private fun stopTransfer(id: String) {
        transfers.cancel(id)
        loadNext(id)
    }

    private fun loadNext(finished: String) {
        autoLoads.ended(finished)?.let { next -> scope.launch { download(next) } }
    }

    private suspend fun dropMedia(id: String) {
        stopTransfer(id)
        messages.attachment(id)?.let { files.delete(it.path) }
        messages.deleteAttachment(id)
    }

    suspend fun retry(message: MessageEntity) {
        val keys = keysOf(message.peerId) ?: return
        if (engine.isWaiting(message.id)) {
            engine.retryNow(message.id)
            return
        }
        val body = if (message.kind == MessageKind.TEXT) Body.Text(message.body) else {
            Body.MediaOffer(offerOf(messages.attachment(message.id)?.takeIf { it.key.size == 32 } ?: return, message.kind))
        }
        messages.setStatus(message.id, MessageStatus.WAITING)
        engine.send(keys, Content(message.id, message.sentAt, body))
    }

    suspend fun clearThread(peerId: String) {
        messages.waitingIds(peerId).forEach { engine.cancel(it) }
        messages.attachmentsOf(peerId).forEach { dropMedia(it.messageId) }
        messages.removeThreadForGood(peerId, System.currentTimeMillis())
        notifier.clear(peerId)
    }

    suspend fun clearAllThreads() {
        autoLoads.clear()
        transfers.cancelAll()
        messages.removeAllForGood(System.currentTimeMillis())
        engine.clear()
        files.deleteAll()
        room.deleteAll()
        notifier.clearAll()
        // The practice people were connected through the links that were just dropped.
        demo?.let {
            it.stop()
            demo = DemoMesh(engine).also { fresh -> fresh.start() }
        }
    }

    suspend fun setFavorite(peerId: String, on: Boolean) = people.setFavorite(peerId, on)
    suspend fun setPinned(peerId: String, on: Boolean) = people.setPinned(peerId, on)
    suspend fun setBlocked(peerId: String, on: Boolean) {
        people.setBlocked(peerId, on)
        if (on) {
            notifier.clear(peerId)
            if (_call.value?.peerId == peerId) endIncomingCall()
        }
        engine.setBlocked(people.blocked().toSet())
    }

    // endregion
    // region Verifying who is who

    val myCode: String get() = CODE_PREFIX + android.util.Base64.encodeToString(identity.keys.encoded(), CODE_FLAGS)

    sealed interface ScanResult {
        data class Verified(val peerId: String, val name: String) : ScanResult
        data object WrongPerson : ScanResult
        data object NotACode : ScanResult
        data object Myself : ScanResult
    }

    /** [expected] is the chat the scan started from, if any. Scanning also adds a person we have never met. */
    suspend fun onScanned(text: String, expected: String?): ScanResult {
        val keys = parseCode(text) ?: return ScanResult.NotACode
        if (keys.peerId == myId) return ScanResult.Myself
        if (expected != null && expected != keys.peerId) return ScanResult.WrongPerson
        val known = people.find(keys.peerId)
        val name = known?.name ?: engine.peers.value[keys.peerId]?.profile?.name ?: "Contact ${keys.peerId.take(4).uppercase()}"
        people.put((known ?: PeerEntity(keys.peerId, name, 1)).copy(publicKey = keys.encoded(), isVerified = true))
        return ScanResult.Verified(keys.peerId, name)
    }

    suspend fun setVerified(peerId: String, on: Boolean) = people.setVerified(peerId, on)

    // endregion
    // region Media

    suspend fun sendPhoto(peerId: String, uri: Uri): Boolean {
        val keys = keysOf(peerId) ?: return false
        val id = ContentId.new()
        val photo = files.importPhoto(uri, id)
        offer(keys, id, MessageKind.IMAGE, photo.file, "photo.jpg", "image/jpeg", width = photo.width, height = photo.height)
        return true
    }

    suspend fun sendFile(peerId: String, uri: Uri): Boolean {
        val keys = keysOf(peerId) ?: return false
        val id = ContentId.new()
        val file = files.importFile(uri, id)
        offer(keys, id, MessageKind.FILE, file.file, file.name, file.mime)
        return true
    }

    suspend fun sendVoice(peerId: String, take: VoiceRecorder.Take): Boolean {
        val keys = keysOf(peerId)
        if (keys == null) {
            take.file.delete()
            return false
        }
        val id = ContentId.new()
        val file = files.fileFor(id, "voice.m4a")
        withContext(Dispatchers.IO) {
            file.parentFile?.mkdirs()
            take.file.copyTo(file, overwrite = true)
            take.file.delete()
        }
        offer(keys, id, MessageKind.VOICE, file, "voice.m4a", "audio/mp4", take.durationMs, waveform = take.waveform)
        return true
    }

    private suspend fun offer(
        to: PeerKeys, id: String, kind: MessageKind, file: File, name: String, mime: String,
        durationMs: Int = 0, width: Int = 0, height: Int = 0, waveform: ByteArray = ByteArray(0)
    ) {
        try {
            val attachment = AttachmentEntity(
                id, name, mime, file.length(), withContext(Dispatchers.IO) { file.sha256() }, Crypto.randomBytes(32),
                file.path, MediaState.OFFERED, 0, durationMs, width, height, waveform
            )
            val content = Content(id, System.currentTimeMillis(), Body.MediaOffer(offerOf(attachment, kind)))
            sending.withLock {
                messages.insertWithMedia(mine(content, to.peerId, kind, ""), attachment)
                engine.send(to, content)
            }
        } catch (e: Throwable) {
            // A copy that no message points to could never be deleted again.
            withContext(NonCancellable) { if (messages.find(id) == null) files.delete(file.path) }
            throw e
        }
    }

    private fun offerOf(a: AttachmentEntity, kind: MessageKind) = MediaInfo(
        when (kind) { MessageKind.IMAGE -> MediaKind.IMAGE; MessageKind.VOICE -> MediaKind.VOICE; else -> MediaKind.FILE },
        a.key, a.sha256, a.size, a.name, a.mime, a.durationMs, a.width, a.height, a.waveform
    )

    private fun itemOf(peerId: String, a: AttachmentEntity) = TransferManager.Item(a.messageId, peerId, a.key, a.sha256, a.size, File(a.path))

    suspend fun download(messageId: String) {
        val message = messages.find(messageId)?.takeIf { !it.outgoing && !it.deleted } ?: return
        val a = messages.attachment(messageId)?.takeIf { it.state != MediaState.READY && it.key.size == 32 } ?: return
        messages.setProgress(messageId, MediaState.TRANSFERRING, a.doneBytes)
        transfers.receive(itemOf(message.peerId, a), a.doneBytes)
        if (a.size - a.doneBytes >= FAST_FROM && settings.now.fastWifi) {
            keysOf(message.peerId)?.let { engine.send(it, content(Body.FastAsk(messageId, FastStream.localAddresses()))) }
        }
    }

    suspend fun cancelDownload(messageId: String) {
        stopTransfer(messageId)
        messages.setProgress(messageId, MediaState.OFFERED, 0)
    }

    private suspend fun hostFast(to: PeerKeys, item: TransferManager.Item, theirs: List<String>) {
        if (!settings.now.fastWifi) return
        val mine = FastStream.localAddresses()
        val server = withContext(Dispatchers.IO) { FastStream.Server(item) }
        val sharedNetwork = FastStream.shared(theirs, mine).isNotEmpty()
        val network = if (sharedNetwork) null else wifi.open()
        if (!sharedNetwork && network == null) return server.close()
        engine.send(to, content(Body.FastOffer(
            item.id, server.port, server.token, network?.name.orEmpty(), network?.passphrase.orEmpty(), if (sharedNetwork) mine else emptyList()
        )))
        server.serve(60_000) { messages.setProgress(item.id, MediaState.TRANSFERRING, it.toLong() * MediaInfo.CHUNK) }
        if (network != null) wifi.leave()
    }

    private suspend fun fetchFast(from: String, offer: Body.FastOffer) {
        val id = offer.target
        if (!settings.now.fastWifi) return
        val direct = offer.network.isNotEmpty()
        val addresses = if (direct) listOfNotNull(wifi.join(WifiDirect.Network(offer.network, offer.passphrase)))
        else FastStream.shared(FastStream.localAddresses(), offer.addresses)
        try {
            for (address in addresses) {
                val start = withContext(meshScope.coroutineContext.minusKey(kotlinx.coroutines.Job)) { transfers.missingFrom(id) } ?: return
                transfers.setFast(id, true)
                val done = FastStream.fetch(address, offer.port, offer.token, start, if (direct) 10_000 else 5_000, { Log.w("FastStream", it) }) { piece ->
                    withContext(meshScope.coroutineContext.minusKey(kotlinx.coroutines.Job)) { transfers.onChunk(from, piece) }
                }
                if (done) return
            }
        } finally {
            transfers.setFast(id, false)
            if (direct) wifi.leave()
        }
    }

    // endregion
    // region Room

    fun posts(area: String) = room.posts(area)

    suspend fun post(area: String, text: String) {
        val me = settings.now
        val body = text.trim().truncateUtf8(PublicPost.MAX_TEXT_BYTES)
        if (body.isEmpty()) return
        val content = content(Body.RoomText(area, me.avatarId, me.name, body))
        room.insert(RoomPostEntity(content.id, area, myId, me.name, me.avatarId, body, content.sentAt, mine = true))
        val packet = engine.postToRoom(content)
        if (area.isNotEmpty()) bridge.postToArea(area, packet)
    }

    fun joinArea(geohash: String) {
        _area.value = geohash
        bridge.setArea(geohash)
    }

    // endregion
    // region Live voice

    private class Stream(val id: String, val peerId: String, val key: ByteArray) {
        val buffer = JitterBuffer()
        @Volatile var lastFrame = System.currentTimeMillis()
    }

    @Volatile private var hearing: Stream? = null
    @Volatile private var talking: Stream? = null
    private var hushing: Job? = null

    /** False when the person is out of reach, someone is already talking, or the microphone is busy. */
    suspend fun startTalking(peerId: String): Boolean {
        hushing?.join()
        if (_call.value != null) return false
        val peer = engine.peers.value[peerId] ?: return false
        val stream = Stream(ContentId.new(), peerId, Crypto.randomBytes(32))
        engine.send(peer.keys, content(Body.LiveStart(stream.id, stream.key)))
        val ok = live.talk { index, frame -> engine.sendLive(peerId, StreamPiece.seal(stream.id, stream.key, index, frame)) }
        if (ok) {
            talking = stream
            _call.value = LiveCall(peerId, true, System.currentTimeMillis())
        }
        return ok
    }

    fun stopTalking() {
        val stream = talking ?: return
        talking = null
        hushing = scope.launch {
            live.hush()
            _call.value = null
            engine.peers.value[stream.peerId]?.let { engine.send(it.keys, content(Body.LiveStop(stream.id))) }
        }
    }

    private val heardStreams = LinkedHashSet<String>()

    private suspend fun hear(from: String, start: Body.LiveStart, sentAt: Long) {
        // Another phone may have carried this one around for hours, or play back a copy.
        if (System.currentTimeMillis() - sentAt > 10 * 60_000 || !heardStreams.add(start.streamId)) return
        if (heardStreams.size > 100) heardStreams.remove(heardStreams.first())
        // Never surprise someone with a stranger's voice: only the open chat or a favourite may speak up.
        val welcome = (visible && openThread == from) || people.find(from)?.isFavorite == true
        if (!welcome || _call.value != null) return
        val stream = Stream(start.streamId, from, start.key)
        hearing = stream
        _call.value = LiveCall(from, false, System.currentTimeMillis())
        live.play(stream.buffer)
        scope.launch {
            while (hearing === stream) {
                delay(500)
                if (System.currentTimeMillis() - stream.lastFrame > 4_000) endIncomingCall()
            }
        }
    }

    fun endIncomingCall() {
        if (hearing == null) return
        hearing = null
        live.stopPlaying()
        _call.value = null
    }

    // endregion

    /** Removes everything, including the identity: to others this phone becomes a new person. */
    suspend fun eraseEverything() {
        identityStore.erase()
        demo?.stop()
        engine.clear()
        radio.stop()
        bridge.stop()
        tor.stop()
        // Nothing may still be writing while the files and settings go.
        withTimeoutOrNull(5_000) {
            scope.coroutineContext.job.cancelAndJoin()
            meshScope.coroutineContext.job.cancelAndJoin()
        }
        db.close()
        app.deleteDatabase(ChatDatabase.NAME)
        files.deleteAll()
        app.cacheDir.deleteRecursively()
        notifier.clearAll()
        for (name in listOf("crash_prefs", "app_update_prefs")) app.getSharedPreferences(name, 0).edit().clear().commit()
        settings.erase()
    }

    private inner class Listener : MeshListener {
        override suspend fun onContent(from: PeerKeys, content: Content): Boolean {
            val id = from.peerId
            val new = content.body is Body.Text || content.body is Body.MediaOffer
            if (new && messages.wasRemoved(content.id, id)) return true // Deleted here, or taken back before it arrived.
            ensurePerson(from)
            when (val body = content.body) {
                is Body.Text -> {
                    val fresh = messages.insert(theirs(content, id, MessageKind.TEXT, body.text)) != -1L
                    if (fresh) announce(id, preview(MessageKind.TEXT, body.text))
                }
                is Body.Edit -> if (messages.edit(body.target, id, false, body.text, content.sentAt) == 0) return settled(id, body.target, content)
                is Body.Delete -> {
                    dropMediaFrom(id, body.target)
                    if (messages.retract(body.target, id, false) == 0 && messages.find(body.target) == null && messages.removedCount(id) < 5_000) {
                        messages.remember(RemovedRow(body.target, id, System.currentTimeMillis()))
                    }
                }
                is Body.Read -> messages.markSeenByPeer(id, body.targets.take(Content.MAX_READ_TARGETS))
                is Body.MediaOffer -> onOffer(id, content, body.media)
                is Body.MediaPull -> {
                    val item = served(id, body.target)
                    if (item == null) engine.send(from, content(Body.MediaGone(body.target))) else transfers.serve(item, body.ranges)
                }
                is Body.MediaDone -> served(id, body.target)?.let { messages.setProgress(it.id, MediaState.READY, it.size) }
                is Body.MediaGone -> messages.find(body.target)?.takeIf { it.peerId == id && !it.outgoing }?.let {
                    stopTransfer(it.id)
                    messages.setProgress(it.id, MediaState.FAILED, 0)
                }
                is Body.FastAsk -> served(id, body.target)?.let { scope.launch { hostFast(from, it, body.addresses) } }
                is Body.FastOffer -> {
                    val fromSender = messages.find(body.target)?.let { it.peerId == id && !it.outgoing } == true
                    if (fromSender && transfers.isReceiving(body.target)) scope.launch { fetchFast(id, body) }
                }
                is Body.LiveStart -> hear(id, body, content.sentAt)
                is Body.LiveStop -> if (hearing?.id == body.streamId) scope.launch {
                    delay(400) // Let the last words play out.
                    if (hearing?.id == body.streamId) endIncomingCall()
                }
                is Body.Ack, is Body.RoomText -> Unit
            }
            return true
        }

        /** An edit can overtake its message. Ask for it again for a while, then let it go. */
        private suspend fun settled(from: String, target: String, content: Content): Boolean =
            messages.find(target) != null || messages.wasRemoved(target, from) || System.currentTimeMillis() - content.sentAt > 25 * 3600_000L

        private suspend fun dropMediaFrom(peerId: String, target: String) {
            if (messages.find(target)?.let { it.peerId == peerId && !it.outgoing } == true) dropMedia(target)
        }

        private suspend fun served(peerId: String, target: String): TransferManager.Item? {
            messages.find(target)?.takeIf { it.outgoing && !it.deleted && it.peerId == peerId } ?: return null
            return messages.attachment(target)?.takeIf { it.key.size == 32 && File(it.path).exists() }?.let { itemOf(peerId, it) }
        }

        private fun theirs(content: Content, peerId: String, kind: MessageKind, body: String): MessageEntity {
            val now = System.currentTimeMillis()
            return MessageEntity(content.id, peerId, false, kind, body, minOf(content.sentAt, now), now, MessageStatus.RECEIVED, isRead = false)
        }

        private suspend fun onOffer(from: String, content: Content, media: MediaInfo) {
            val kind = when (media.kind) { MediaKind.IMAGE -> MessageKind.IMAGE; MediaKind.VOICE -> MessageKind.VOICE; MediaKind.FILE -> MessageKind.FILE }
            val attachment = AttachmentEntity(
                content.id, media.name, media.mime, media.size, media.sha256, media.key, files.fileFor(content.id, media.name).path,
                MediaState.OFFERED, 0, media.durationMs, media.width, media.height, media.waveform
            )
            if (!messages.insertWithMedia(theirs(content, from, kind, ""), attachment)) return
            announce(from, preview(kind, media.name))
            if (media.size <= settings.now.autoDownloadBytes && mayLoad(from, media.size) && autoLoads.begin(content.id, from)) download(content.id)
        }

        /** Strangers don't get to fill this phone. Their files wait for a tap. */
        private suspend fun mayLoad(from: String, size: Long): Boolean {
            val person = people.find(from)
            val trusted = person?.isFavorite == true || person?.isVerified == true || messages.haveWrittenTo(from)
            return trusted && messages.loadedFrom(from, System.currentTimeMillis() - 24L * 3600 * 1000) + size <= AUTO_PER_DAY
        }

        private suspend fun announce(peerId: String, text: String) {
            if (visible && openThread == peerId) {
                if (settings.now.sounds) notifier.chime()
                markRead(peerId)
                return
            }
            if (settings.now.notifications) {
                val person = people.find(peerId)
                notifier.message(peerId, person?.name ?: "Someone", person?.avatarId ?: 1, text, System.currentTimeMillis())
            }
        }

        suspend fun ensurePerson(keys: PeerKeys) {
            val known = people.find(keys.peerId)
            if (known?.publicKey != null) return
            val profile = engine.peers.value[keys.peerId]?.profile ?: Profile("Contact ${keys.peerId.take(4).uppercase()}", 1)
            people.put((known ?: PeerEntity(keys.peerId, profile.name, profile.avatarId)).copy(publicKey = keys.encoded(), lastSeen = System.currentTimeMillis()))
            if (known == null) people.trimStrangers(MAX_STRANGERS)
        }

        override suspend fun onDelivered(contentId: String) {
            messages.setStatus(contentId, MessageStatus.DELIVERED)
        }

        override suspend fun onExpired(contentId: String) {
            messages.setStatus(contentId, MessageStatus.FAILED)
        }

        override suspend fun onRoomPost(from: PeerKeys, content: Content) {
            val body = content.body as? Body.RoomText ?: return
            if (body.room.length > 12 || body.text.isBlank() || body.text.toByteArray().size > PublicPost.MAX_TEXT_BYTES) return
            val at = minOf(content.sentAt, System.currentTimeMillis())
            room.insert(RoomPostEntity(content.id, body.room, from.peerId, body.name, body.avatarId, body.text, at, mine = false))
            room.trim(body.room, 500)
        }

        override suspend fun onChunk(from: String, piece: StreamPiece) {
            transfers.onChunk(from, piece)
        }

        override fun onLive(from: String, piece: StreamPiece) {
            val stream = hearing?.takeIf { it.id == piece.streamId && it.peerId == from } ?: return
            val frame = runCatching { piece.open(stream.key) }.getOrNull() ?: return
            stream.lastFrame = System.currentTimeMillis()
            stream.buffer.put(piece.index, frame)
        }

        override suspend fun onPeerSeen(peer: MeshPeer) {
            val known = people.find(peer.peerId)
            people.put(
                (known ?: PeerEntity(peer.peerId, "", 1)).copy(
                    name = peer.profile.name, avatarId = peer.profile.avatarId,
                    publicKey = peer.keys.encoded(), lastSeen = System.currentTimeMillis()
                )
            )
            if (known == null) people.trimStrangers(MAX_STRANGERS)
            transfers.onReachable(peer.peerId)
            messages.unfinishedFrom(peer.peerId).filterNot { transfers.isReceiving(it.messageId) }.forEach { download(it.messageId) }
        }

        override fun onNoRoute(packet: Packet) = bridge.mail(packet)
    }

    private inner class TransferPort : TransferManager.Port {
        override suspend fun offerChunk(to: String, piece: StreamPiece) = engine.offerChunk(to, piece)
        override suspend fun send(to: String, body: Body) { keysOf(to)?.let { engine.send(it, content(body)) } }
        override fun reachable(peerId: String) = peerId in engine.peers.value
        override suspend fun progress(id: String, state: MediaState, doneBytes: Long) {
            messages.setProgress(id, state, doneBytes)
            if (state != MediaState.TRANSFERRING) loadNext(id)
        }
    }

    /** Files that load by themselves: a few at a time from each person, while the others wait their turn. */
    private class AutoLoads {
        private val active = HashMap<String, String>()
        private val queue = LinkedHashMap<String, String>()

        /** True when this one may start right away. */
        @Synchronized fun begin(id: String, peerId: String): Boolean {
            if (active.values.count { it == peerId } < 3) {
                active[id] = peerId
                return true
            }
            if (queue.size < 200) queue[id] = peerId
            return false
        }

        /** The file to start next, if any. */
        @Synchronized fun ended(id: String): String? {
            queue.remove(id)
            val peerId = active.remove(id) ?: return null
            val next = queue.entries.firstOrNull { it.value == peerId }?.key ?: return null
            queue.remove(next)
            active[next] = peerId
            return next
        }

        @Synchronized fun clear() {
            active.clear()
            queue.clear()
        }
    }

    private inner class Courier : CourierStore {
        private val dao = db.courierDao()
        override suspend fun loadAll() = dao.all().map { CourierEntry(it.key, it.src, it.dst, it.payload, it.createdAt, it.own) }
        override suspend fun put(entry: CourierEntry) {
            dao.put(CourierRow(entry.key, entry.src, entry.dst, entry.payload, entry.createdAt, entry.own))
        }
        override suspend fun remove(keys: List<String>) { keys.chunked(500).forEach { dao.remove(it) } }
    }

    companion object {
        const val LEGACY = "legacy-"
        private const val FAST_FROM = 1_000_000L
        private const val AUTO_PER_DAY = 300L * 1024 * 1024
        private const val MAX_STRANGERS = 500
        private const val OFFER_EVERY_MS = 4 * 3600_000L
        private const val CODE_PREFIX = "bchat:v2:"
        private const val CODE_FLAGS = android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
        private val GEO = Regex("^geo:(-?\\d{1,3}\\.\\d+),(-?\\d{1,3}\\.\\d+)$")

        fun parseCode(text: String): PeerKeys? {
            if (!text.startsWith(CODE_PREFIX)) return null
            return runCatching { PeerKeys.decode(android.util.Base64.decode(text.removePrefix(CODE_PREFIX), CODE_FLAGS)) }.getOrNull()
        }

        fun geoOf(text: String): Pair<Double, Double>? = GEO.find(text)?.let { it.groupValues[1].toDouble() to it.groupValues[2].toDouble() }

        fun preview(kind: MessageKind, text: String): String = when (kind) {
            MessageKind.TEXT -> if (geoOf(text) != null) "Location" else text
            MessageKind.IMAGE -> "Photo"
            MessageKind.VOICE -> "Voice note"
            MessageKind.FILE -> text.ifEmpty { "File" }
        }
    }
}
