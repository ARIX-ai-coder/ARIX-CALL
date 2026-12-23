package com.arixon.arixcall

import android.content.Context
import android.media.AudioManager
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.Camera1Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.EglBase
import org.webrtc.SurfaceTextureHelper
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule

/**
 * Audio-only WebRTC transport. WebRTC encrypts media in transit with DTLS-SRTP;
 * this class does not implement identity-verified application E2EE.
 */
internal class ArixAudioEngine(
    private val context: Context,
    private val sendSignal: (JSONObject) -> Unit,
    private val onState: (String) -> Unit
) {
    private var factory: PeerConnectionFactory? = null
    private var audioDeviceModule: JavaAudioDeviceModule? = null
    private var remoteDescriptionReady = false
    private var localDescriptionReady = false
    private val pendingRemoteIce = mutableListOf<IceCandidate>()
    private val pendingLocalIce = mutableListOf<IceCandidate>()
    private var audioSource: AudioSource? = null
    private var localTrack: AudioTrack? = null
    private var peer: PeerConnection? = null
    private var audioManager: AudioManager? = null
    private var muted = false
    private var speaker = false
    private var disposed = false
    private var eglBase: EglBase? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var cameraCapturer: CameraVideoCapturer? = null
    var localRenderer: SurfaceViewRenderer? = null
        private set
    var remoteRenderer: SurfaceViewRenderer? = null
        private set

    @Synchronized
    fun start(withVideo: Boolean = false): Boolean {
        if (disposed) return false
        if (peer != null) return true
        return runCatching {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                    .createInitializationOptions()
            )
            audioDeviceModule = JavaAudioDeviceModule.builder(context.applicationContext).createAudioDeviceModule()
            factory = PeerConnectionFactory.builder().setAudioDeviceModule(audioDeviceModule).createPeerConnectionFactory()

            val iceServers = listOf(
                PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer()
            )
            val config = PeerConnection.RTCConfiguration(iceServers)
            config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            peer = factory?.createPeerConnection(config, observer)
                ?: error("Could not create WebRTC peer connection")
            audioSource = factory?.createAudioSource(MediaConstraints())
                ?: error("Could not create microphone audio source")
            localTrack = factory?.createAudioTrack("ARIX_CALL_AUDIO", audioSource)
                ?: error("Could not create microphone audio track")
            peer?.addTrack(localTrack, listOf("ARIX_CALL_STREAM"))
            if (withVideo) setupVideo()
            audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audioManager?.mode = AudioManager.MODE_IN_COMMUNICATION
            audioManager?.isSpeakerphoneOn = false
            onState("Microphone ready • waiting for peer")
            true
        }.getOrElse {
            onState("Audio setup failed: ${it.message ?: "unknown error"}")
            release()
            false
        }
    }

    private val observer = object : PeerConnection.Observer {
        override fun onSignalingChange(state: PeerConnection.SignalingState) {}
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
            when (state) {
                PeerConnection.IceConnectionState.CONNECTED,
                PeerConnection.IceConnectionState.COMPLETED -> onState("Audio connected")
                PeerConnection.IceConnectionState.DISCONNECTED -> onState("Audio temporarily disconnected")
                PeerConnection.IceConnectionState.FAILED -> onState("Network path failed • TURN may be required")
                PeerConnection.IceConnectionState.CLOSED -> onState("Audio connection closed")
                else -> {}
            }
        }
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
        override fun onIceCandidate(candidate: IceCandidate) {
            if (localDescriptionReady) sendLocalIce(candidate) else pendingLocalIce.add(candidate)
        }
        override fun onIceCandidatesRemoved(candidates: Array<IceCandidate>) {}
        override fun onAddStream(stream: org.webrtc.MediaStream) {}
        override fun onRemoveStream(stream: org.webrtc.MediaStream) {}
        override fun onDataChannel(channel: org.webrtc.DataChannel) { channel.close() }
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: org.webrtc.RtpReceiver, streams: Array<out org.webrtc.MediaStream>) {
            (receiver.track() as? AudioTrack)?.setEnabled(true)
            (receiver.track() as? VideoTrack)?.let { track -> remoteRenderer?.let(track::addSink); track.setEnabled(true) }
            onState("Remote media track received")
        }
        override fun onTrack(transceiver: org.webrtc.RtpTransceiver) {
            (transceiver.receiver.track() as? AudioTrack)?.setEnabled(true)
            (transceiver.receiver.track() as? VideoTrack)?.let { track -> remoteRenderer?.let(track::addSink); track.setEnabled(true) }
            onState("Remote media track received")
        }
        override fun onConnectionChange(state: PeerConnection.PeerConnectionState) {
            if (state == PeerConnection.PeerConnectionState.FAILED) onState("Peer connection failed")
        }
    }


    private fun setupVideo() {
        val root = context.applicationContext
        eglBase = EglBase.create()
        val egl = eglBase ?: error("EGL initialization failed")
        localRenderer = SurfaceViewRenderer(context).also {
            it.init(egl.eglBaseContext, null)
            it.setMirror(true)
            it.setEnableHardwareScaler(true)
        }
        remoteRenderer = SurfaceViewRenderer(context).also {
            it.init(egl.eglBaseContext, null)
            it.setMirror(false)
            it.setEnableHardwareScaler(true)
        }
        val enumerator = if (Camera2Enumerator.isSupported(root)) Camera2Enumerator(root) else Camera1Enumerator(true)
        val names = enumerator.deviceNames
        val cameraName = names.firstOrNull { enumerator.isFrontFacing(it) } ?: names.firstOrNull()
            ?: error("No camera is available")
        cameraCapturer = enumerator.createCapturer(cameraName, null) ?: error("Could not open camera")
        surfaceTextureHelper = SurfaceTextureHelper.create("ARIXCameraThread", egl.eglBaseContext)
            ?: error("Could not create camera texture helper")
        videoSource = factory?.createVideoSource(cameraCapturer!!.isScreencast)
            ?: error("Could not create video source")
        cameraCapturer!!.initialize(surfaceTextureHelper, root, videoSource!!.capturerObserver)
        cameraCapturer!!.startCapture(640, 480, 24)
        videoTrack = factory?.createVideoTrack("ARIX_CALL_VIDEO", videoSource)
            ?: error("Could not create video track")
        localRenderer?.let(videoTrack!!::addSink)
        peer?.addTrack(videoTrack, listOf("ARIX_CALL_STREAM"))
        onState("Camera ready • waiting for peer")
    }

    fun setCameraEnabled(enabled: Boolean) {
        videoTrack?.setEnabled(enabled)
    }

    fun switchCamera() {
        cameraCapturer?.switchCamera(null)
    }

    fun createOffer() {
        val connection = peer ?: return
        connection.createOffer(object : SdpObserver {
            override fun onCreateSuccess(description: SessionDescription) {
                localDescriptionReady = false
                connection.setLocalDescription(object : SdpObserver {
                    override fun onSetSuccess() {
                        localDescriptionReady = true
                        sendSignal(JSONObject().put("type", "offer").put("sdp", description.description))
                        flushLocalIce()
                        onState("Offer sent • waiting for answer")
                    }
                    override fun onSetFailure(error: String) { onState("Could not set local offer: $error") }
                    override fun onCreateSuccess(value: SessionDescription) {}
                    override fun onCreateFailure(error: String) {}
                }, description)
            }
            override fun onSetSuccess() {}
            override fun onCreateFailure(error: String) { onState("Offer failed: $error") }
            override fun onSetFailure(error: String) { onState("Could not set offer: $error") }
        }, MediaConstraints())
    }

    fun acceptOffer(sdp: String) {
        val connection = peer ?: return
        connection.setRemoteDescription(object : SdpObserver {
            override fun onSetSuccess() {
                remoteDescriptionReady = true
                flushRemoteIce()
                connection.createAnswer(object : SdpObserver {
                    override fun onCreateSuccess(description: SessionDescription) {
                        localDescriptionReady = false
                        connection.setLocalDescription(object : SdpObserver {
                            override fun onSetSuccess() {
                                localDescriptionReady = true
                                sendSignal(JSONObject().put("type", "answer").put("sdp", description.description))
                                flushLocalIce()
                                onState("Answer sent • connecting audio")
                            }
                            override fun onSetFailure(error: String) { onState("Could not set local answer: $error") }
                            override fun onCreateSuccess(value: SessionDescription) {}
                            override fun onCreateFailure(error: String) {}
                        }, description)
                    }
                    override fun onSetSuccess() {}
                    override fun onCreateFailure(error: String) { onState("Answer failed: $error") }
                    override fun onSetFailure(error: String) { onState("Could not set answer: $error") }
                }, MediaConstraints())
            }
            override fun onCreateSuccess(description: SessionDescription) {}
            override fun onCreateFailure(error: String) {}
            override fun onSetFailure(error: String) { onState("Remote offer rejected: $error") }
        }, SessionDescription(SessionDescription.Type.OFFER, sdp))
    }

    fun acceptAnswer(sdp: String) {
        peer?.setRemoteDescription(object : SdpObserver {
            override fun onSetSuccess() {
                remoteDescriptionReady = true
                flushRemoteIce()
                onState("Remote answer applied • connecting audio")
            }
            override fun onSetFailure(error: String) { onState("Remote answer rejected: $error") }
            override fun onCreateSuccess(value: SessionDescription) {}
            override fun onCreateFailure(error: String) {}
        }, SessionDescription(SessionDescription.Type.ANSWER, sdp))
    }

    fun addRemoteIce(packet: JSONObject) {
        val mid = packet.optString("sdpMid").takeIf { it.isNotBlank() }
        val line = packet.optInt("sdpMLineIndex", 0)
        val candidate = packet.optString("candidate")
        if (candidate.isNotBlank()) {
            val ice = IceCandidate(mid, line, candidate)
            if (remoteDescriptionReady) peer?.addIceCandidate(ice) else pendingRemoteIce.add(ice)
        }
    }

    private fun flushRemoteIce() {
        pendingRemoteIce.forEach { peer?.addIceCandidate(it) }
        pendingRemoteIce.clear()
    }

    private fun sendLocalIce(candidate: IceCandidate) {
        sendSignal(JSONObject().put("type", "ice").put("sdpMid", candidate.sdpMid)
            .put("sdpMLineIndex", candidate.sdpMLineIndex).put("candidate", candidate.sdp))
    }

    private fun flushLocalIce() {
        pendingLocalIce.forEach { sendLocalIce(it) }
        pendingLocalIce.clear()
    }

    fun setMuted(value: Boolean) {
        muted = value
        localTrack?.setEnabled(!value)
    }

    fun setSpeaker(value: Boolean) {
        speaker = value
        audioManager?.isSpeakerphoneOn = value
    }

    fun release() {
        if (disposed) return
        disposed = true
        runCatching { localTrack?.setEnabled(false); localTrack?.dispose() }
        runCatching { cameraCapturer?.stopCapture() }
        runCatching { cameraCapturer?.dispose() }
        runCatching { videoTrack?.dispose() }
        runCatching { videoSource?.dispose() }
        runCatching { surfaceTextureHelper?.dispose() }
        runCatching { localRenderer?.release() }
        runCatching { remoteRenderer?.release() }
        runCatching { eglBase?.release() }
        runCatching { audioSource?.dispose() }
        runCatching { peer?.close(); peer?.dispose() }
        runCatching { factory?.dispose() }
        runCatching { audioDeviceModule?.release() }
        runCatching {
            audioManager?.isSpeakerphoneOn = false
            audioManager?.mode = AudioManager.MODE_NORMAL
        }
        localTrack = null
        audioSource = null
        cameraCapturer = null
        videoTrack = null
        videoSource = null
        surfaceTextureHelper = null
        localRenderer = null
        remoteRenderer = null
        eglBase = null
        peer = null
        factory = null
        audioDeviceModule = null
        pendingRemoteIce.clear()
        pendingLocalIce.clear()
        remoteDescriptionReady = false
        localDescriptionReady = false
    }

    private fun simpleObserver(label: String) = object : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) {}
        override fun onSetSuccess() { onState(label) }
        override fun onCreateFailure(error: String) { onState(error) }
        override fun onSetFailure(error: String) { onState(error) }
    }
}
