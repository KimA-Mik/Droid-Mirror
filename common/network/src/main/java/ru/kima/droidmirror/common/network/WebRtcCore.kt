package ru.kima.droidmirror.common.network

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.EglBase
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionDependencies
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpCapabilities
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Owns the WebRTC Android initialization, shared EGL context and [PeerConnectionFactory].
 *
 * The factory is shared by host and viewer sessions; per-session peer connections are created
 * through [createPeerConnection].
 */
@Singleton
class WebRtcCore @Inject constructor(
    @ApplicationContext context: Context,
) : Closeable {
    val applicationContext: Context = context.applicationContext

    private val eglBase: EglBase = EglBase.create()
    val eglBaseContext: EglBase.Context
        get() = eglBase.eglBaseContext

    private val peerConnectionFactory: PeerConnectionFactory = createFactory()

    private val encoderRateLock = Any()

    @Volatile
    private var encoderRateLimits: VideoEncodingProfile? = null
    private var encoderRateOwner: Any? = null

    @Volatile
    private var released = false

    fun createPeerConnection(observer: PeerConnection.Observer): PeerConnection {
        check(!released) { "WebRtcCore has been released" }
        val configuration =
            PeerConnection.RTCConfiguration(emptyList<PeerConnection.IceServer>()).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                iceTransportsType = PeerConnection.IceTransportsType.ALL
                bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
                rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
                continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
                enableCpuOveruseDetection = true
                enableImplicitRollback = true
                enableDscp = true
            }
        val dependencies = PeerConnectionDependencies.builder(observer)
            .createPeerConnectionDependencies()
        return peerConnectionFactory.createPeerConnection(configuration, dependencies)
            ?: throw WebRtcException("Failed to create PeerConnection")
    }

    fun createVideoSource(isScreencast: Boolean): VideoSource {
        check(!released) { "WebRtcCore has been released" }
        return peerConnectionFactory.createVideoSource(isScreencast)
    }

    fun createVideoTrack(id: String, source: VideoSource): VideoTrack {
        check(!released) { "WebRtcCore has been released" }
        return peerConnectionFactory.createVideoTrack(id, source)
    }

    fun createSurfaceTextureHelper(name: String): SurfaceTextureHelper {
        check(!released) { "WebRtcCore has been released" }
        return SurfaceTextureHelper.create(name, eglBase.eglBaseContext)
    }

    fun videoSenderCodecCapabilities(): List<RtpCapabilities.CodecCapability> {
        check(!released) { "WebRtcCore has been released" }
        return peerConnectionFactory
            .getRtpSenderCapabilities(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO)
            .codecs
            .orEmpty()
    }

    fun videoReceiverCodecCapabilities(): List<RtpCapabilities.CodecCapability> {
        check(!released) { "WebRtcCore has been released" }
        return peerConnectionFactory
            .getRtpReceiverCapabilities(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO)
            .codecs
            .orEmpty()
    }

    internal fun setEncoderRateLimits(owner: Any, limits: VideoEncodingProfile?) {
        synchronized(encoderRateLock) {
            if (limits == null) {
                if (encoderRateOwner === owner) {
                    encoderRateOwner = null
                    encoderRateLimits = null
                }
            } else {
                encoderRateOwner = owner
                encoderRateLimits = limits
            }
        }
    }

    override fun close() {
        if (released) return
        released = true
        runCatching { peerConnectionFactory.dispose() }
        runCatching { eglBase.release() }
    }

    private fun createFactory(): PeerConnectionFactory {
        ensureNativeInitialized(applicationContext)
        val encoderFactory = RateLimitedVideoEncoderFactory(
            eglContext = eglBase.eglBaseContext,
            limitsProvider = { encoderRateLimits },
        )
        val decoderFactory = DefaultVideoDecoderFactory(eglBase.eglBaseContext)
        return PeerConnectionFactory.builder()
            .setFieldTrials(LOW_LATENCY_FIELD_TRIALS)
            .setVideoEncoderFactory(encoderFactory)
            .setVideoDecoderFactory(decoderFactory)
            .createPeerConnectionFactory()
    }

    companion object {
        private val nativeInitialized = AtomicBoolean(false)

        /**
         * Keeps the video path optimized for real-time remote control:
         * - caps the receiver jitter buffer at 100 ms instead of letting it grow with Wi-Fi jitter;
         * - stamps matching playout-delay hints on outgoing frames;
         * - paces decoded frames instead of decoding a backlog and showing stale frames;
         * - reduces the encoder congestion window so bandwidth drops discard frames rather than
         *   queueing them and adding latency.
         */
        internal const val LOW_LATENCY_FIELD_TRIALS =
            "WebRTC-ForcePlayoutDelay/min_ms:0,max_ms:100/" +
                    "WebRTC-ForceSendPlayoutDelay/min_ms:0,max_ms:100/" +
                    "WebRTC-ZeroPlayoutDelay/min_pacing:12ms,max_decode_queue_size:2/" +
                    "WebRTC-CongestionWindow/QueueSize:150,MinBitrate:30000,DropFrame:true/"

        private fun ensureNativeInitialized(context: Context) {
            if (nativeInitialized.compareAndSet(false, true)) {
                val options = PeerConnectionFactory.InitializationOptions.builder(context)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions()
                PeerConnectionFactory.initialize(options)
            }
        }
    }
}
