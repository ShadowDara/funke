package app.funke

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.*
import java.util.UUID

/** 1:1-Anrufe nach dem Matrix-VoIP-Standard (m.call.*, Version 1). */
object Calls {
    var active by mutableStateOf<Call?>(null)
    val egl: EglBase by lazy { EglBase.create() }
    private var factory: PeerConnectionFactory? = null

    fun factory(c: Context) = factory ?: run {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(c.applicationContext).createInitializationOptions())
        PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory().also { factory = it }
    }

    fun start(c: Context, m: Matrix, room: Room, video: Boolean) = m.run {
        if (active != null) return@run
        val members = m.call("GET", "rooms/${Uri.encode(room.id)}/joined_members").getJSONObject("joined")
        require(members.length() == 2) { "Anrufe gehen derzeit nur zu zweit" }
        val call = Call(c.applicationContext, m, room.id, room.title, UUID.randomUUID().toString(), video, false)
        active = call
        try { call.connect() } catch (e: Exception) { call.close(); throw e }
    }

    /** Wird für jedes Ereignis aus der Timeline aufgerufen. */
    fun handle(c: Context, m: Matrix, raw: JSONObject, room: String) {
        var type = raw.optString("type")
        var content = raw.optJSONObject("content") ?: return
        if (type == "m.room.encrypted") {
            val clear = m.crypto?.decrypt(raw, room) ?: return
            type = clear.getString("type")
            content = clear.getJSONObject("content")
        }
        if (!type.startsWith("m.call.")) return
        val id = content.optString("call_id")
        val own = raw.optString("sender") == m.me
        val call = active?.takeIf { it.id == id && it.room == room }
        if (type == "m.call.invite") {
            val lifetime = content.optLong("lifetime", 60000)
            if (own || call != null || System.currentTimeMillis() - raw.optLong("origin_server_ts") > lifetime) return
            if (content.optString("invitee").let { it.isNotEmpty() && it != m.me }) return
            Push.stopRinging(c, m.slot, room) // ab jetzt klingelt der Anrufbildschirm
            val offer = content.getJSONObject("offer").getString("sdp")
            val new = Call(c.applicationContext, m, room, m.rooms[room]?.title ?: "Anruf", id, offer.contains("m=video"), true)
            new.offer = offer
            if (active != null) new.end("m.call.hangup", "user_busy", keep = true) else { active = new; new.ring(lifetime) }
            return
        }
        if (call == null || content.optString("party_id") == call.party) return
        when (type) {
            "m.call.candidates" -> if (!own) call.remoteCandidates(content.getJSONArray("candidates"))
            "m.call.answer" -> if (own) { if (call.ringing) call.close() }
                else call.answered(content.getJSONObject("answer").getString("sdp"), content.optString("party_id"))
            "m.call.select_answer" -> if (call.incoming && content.optString("selected_party_id") != call.party) call.close()
            "m.call.hangup", "m.call.reject" -> if (!own || call.ringing) call.close()
        }
    }
}

class Call(private val context: Context, private val m: Matrix, val room: String, val title: String,
           val id: String, val video: Boolean, val incoming: Boolean) {
    val party = UUID.randomUUID().toString().take(8)
    var offer = ""
    var ringing by mutableStateOf(incoming); private set
    var status by mutableStateOf(if (incoming) "Eingehender Anruf" else "Ruft an …"); private set
    var muted by mutableStateOf(false); private set
    var speaker by mutableStateOf(video); private set
    var localVideo by mutableStateOf<VideoTrack?>(null); private set
    var remoteVideo by mutableStateOf<VideoTrack?>(null); private set

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val audio = context.getSystemService(AudioManager::class.java)
    private var peer: PeerConnection? = null
    private var capturer: CameraVideoCapturer? = null
    private var helper: SurfaceTextureHelper? = null
    private var videoSource: VideoSource? = null
    private var audioSource: AudioSource? = null
    private var microphone: AudioTrack? = null
    private var ringtone: android.media.Ringtone? = null
    private var remoteSet = false
    private var closed = false
    private var connected = false
    private var answeredBy: String? = null
    private val pendingRemote = mutableListOf<IceCandidate>()
    private val pendingLocal = mutableListOf<JSONObject>()

    // Eine Warteschlange, damit Angebot, Kandidaten und Auflegen in der richtigen Reihenfolge ankommen.
    private val outbox = Channel<Pair<String, JSONObject>>(Channel.UNLIMITED)

    private var sender: Job? = null

    init {
        sender = scope.launch {
            for ((type, content) in outbox) runCatching { m.post(room, content, type) }
                .onFailure { m.error = "Anruf: ${it.message}" }
        }
    }

    private fun send(type: String, content: JSONObject) {
        outbox.trySend(type to content.put("call_id", id).put("party_id", party).put("version", "1"))
    }

    fun ring(lifetime: Long) {
        ringtone = RingtoneManager.getRingtone(context, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))
        ringtone?.play()
        scope.launch { delay(lifetime); if (ringing) close() }
    }

    fun accept() {
        ringing = false
        ringtone?.stop()
        status = "Verbinde …"
        scope.launch {
            runCatching { connect() }.onFailure { m.error = "Anruf: ${it.message}"; end("m.call.hangup", "unknown_error") }
        }
    }

    suspend fun connect() {
        val turn = runCatching { m.call("GET", "voip/turnServer") }.getOrNull()
        if (closed) return
        val servers = turn?.optJSONArray("uris")?.let { a ->
            listOf(PeerConnection.IceServer.builder((0 until a.length()).map { a.getString(it) })
                .setUsername(turn.optString("username")).setPassword(turn.optString("password")).createIceServer())
        } ?: emptyList()
        val factory = Calls.factory(context)
        val config = PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
        val pc = factory.createPeerConnection(config, observer) ?: error("WebRTC nicht verfügbar")
        peer = pc
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        route()
        audioSource = factory.createAudioSource(MediaConstraints())
        microphone = factory.createAudioTrack("audio", audioSource).also { pc.addTrack(it, listOf("funke")) }
        if (video) camera(factory, pc)
        if (incoming) {
            pc.setRemoteDescription(sdp { remoteReady(); pc.createAnswer(sdp { publish(it) }, MediaConstraints()) },
                SessionDescription(SessionDescription.Type.OFFER, offer))
        } else {
            pc.createOffer(sdp { publish(it) }, MediaConstraints())
            scope.launch { delay(60000); if (answeredBy == null) end("m.call.hangup", "invite_timeout") }
        }
    }

    private fun camera(factory: PeerConnectionFactory, pc: PeerConnection) {
        val cameras = Camera2Enumerator(context)
        val name = cameras.deviceNames.firstOrNull { cameras.isFrontFacing(it) } ?: cameras.deviceNames.firstOrNull() ?: return
        val cam = cameras.createCapturer(name, null)
        val source = factory.createVideoSource(false)
        helper = SurfaceTextureHelper.create("camera", Calls.egl.eglBaseContext)
        cam.initialize(helper, context, source.capturerObserver)
        cam.startCapture(1280, 720, 30)
        capturer = cam
        videoSource = source
        localVideo = factory.createVideoTrack("video", source).also { pc.addTrack(it, listOf("funke")) }
    }

    private fun publish(description: SessionDescription) {
        peer?.setLocalDescription(sdp {
            val body = JSONObject().put("type", description.type.canonicalForm()).put("sdp", description.description)
            if (incoming) send("m.call.answer", JSONObject().put("answer", body))
            else send("m.call.invite", JSONObject().put("offer", body).put("lifetime", 60000))
            flushCandidates()
        }, description)
    }

    private var described = false
    private fun flushCandidates() {
        described = true
        if (pendingLocal.isEmpty()) return
        send("m.call.candidates", JSONObject().put("candidates", JSONArray(pendingLocal)))
        pendingLocal.clear()
    }

    fun answered(sdpText: String, other: String) {
        if (incoming || answeredBy != null) return
        answeredBy = other
        status = "Verbinde …"
        send("m.call.select_answer", JSONObject().put("selected_party_id", other))
        peer?.setRemoteDescription(sdp { remoteReady() }, SessionDescription(SessionDescription.Type.ANSWER, sdpText))
    }

    fun remoteCandidates(list: JSONArray) {
        for (i in 0 until list.length()) {
            val c = list.getJSONObject(i)
            val line = c.optString("candidate")
            if (line.isEmpty()) continue
            val candidate = IceCandidate(c.optString("sdpMid"), c.optInt("sdpMLineIndex"), line)
            if (remoteSet) peer?.addIceCandidate(candidate) else pendingRemote += candidate
        }
    }

    private fun remoteReady() {
        remoteSet = true
        pendingRemote.forEach { peer?.addIceCandidate(it) }
        pendingRemote.clear()
    }

    /** WebRTC ruft aus eigenen Threads zurück, deshalb alles auf den Hauptthread. */
    private fun onMain(block: () -> Unit) { main.post { if (!closed) block() } }

    private fun sdp(success: (SessionDescription) -> Unit) = object : SdpObserver {
        private var created: SessionDescription? = null
        override fun onCreateSuccess(d: SessionDescription) = onMain { success(d) }
        override fun onSetSuccess() = onMain { success(created ?: SessionDescription(SessionDescription.Type.OFFER, "")) }
        override fun onCreateFailure(e: String?) = onMain { m.error = "Anruf: $e"; end("m.call.hangup", "unknown_error") }
        override fun onSetFailure(e: String?) = onCreateFailure(e)
    }

    private val observer = object : PeerConnection.Observer {
        override fun onIceCandidate(c: IceCandidate) = onMain {
            pendingLocal += JSONObject().put("candidate", c.sdp).put("sdpMid", c.sdpMid).put("sdpMLineIndex", c.sdpMLineIndex)
            // Kurz sammeln, sonst bremst der Server wegen zu vieler Ereignisse.
            if (described && pendingLocal.size == 1) scope.launch { delay(500); flushCandidates() }
        }
        override fun onTrack(t: RtpTransceiver) = onMain { (t.receiver.track() as? VideoTrack)?.let { remoteVideo = it } }
        override fun onConnectionChange(state: PeerConnection.PeerConnectionState) = onMain {
            if (state == PeerConnection.PeerConnectionState.CONNECTED && !connected) {
                connected = true
                scope.launch {
                    var s = 0
                    while (true) { status = "%d:%02d".format(s / 60, s % 60); delay(1000); s++ }
                }
            }
            if (state == PeerConnection.PeerConnectionState.FAILED) {
                m.error = "Anruf: keine Verbindung (TURN-Server nötig?)"
                end("m.call.hangup", "ice_failed")
            }
        }
        override fun onSignalingChange(s: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {}
        override fun onIceConnectionReceivingChange(b: Boolean) {}
        override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {}
        override fun onIceCandidatesRemoved(c: Array<out IceCandidate>?) {}
        override fun onAddStream(s: MediaStream?) {}
        override fun onRemoveStream(s: MediaStream?) {}
        override fun onDataChannel(d: DataChannel?) {}
        override fun onRenegotiationNeeded() {}
    }

    fun toggleMute() { muted = !muted; microphone?.setEnabled(!muted) }
    fun toggleSpeaker() { speaker = !speaker; route() }
    fun switchCamera() { capturer?.switchCamera(null) }

    @Suppress("DEPRECATION")
    private fun route() {
        if (Build.VERSION.SDK_INT >= 31) {
            if (speaker) audio.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                ?.let { audio.setCommunicationDevice(it) }
            else audio.clearCommunicationDevice()
        } else audio.isSpeakerphoneOn = speaker
    }

    fun hangUp() = if (ringing) end("m.call.reject", null) else end("m.call.hangup", "user_hangup")

    /** keep: nur die Nachricht senden, ein anderer Anruf läuft gerade. */
    fun end(type: String, reason: String?, keep: Boolean = false) {
        if (closed) return
        send(type, JSONObject().apply { if (reason != null) put("reason", reason) })
        close(keep)
    }

    fun close(keep: Boolean = false) {
        if (closed) return
        closed = true
        outbox.close() // bereits eingereihte Nachrichten werden noch gesendet
        ringtone?.stop()
        scope.coroutineContext[Job]?.children?.filter { it != sender }?.forEach { it.cancel() }
        runCatching { capturer?.stopCapture() }
        capturer?.dispose()
        localVideo = null
        remoteVideo = null
        peer?.dispose()
        videoSource?.dispose()
        audioSource?.dispose()
        helper?.dispose()
        if (!keep) {
            if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice()
            audio.mode = AudioManager.MODE_NORMAL
            Calls.active = null
        }
    }
}
