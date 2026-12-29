package ru.kima.droidmirror.common.network

import org.webrtc.EglBase
import org.webrtc.HardwareVideoEncoderFactory
import org.webrtc.SoftwareVideoEncoderFactory
import org.webrtc.VideoCodecInfo
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoEncoder
import org.webrtc.VideoEncoderFactory
import org.webrtc.VideoEncoderFallback
import org.webrtc.VideoFrame

/**
 * Wraps Android hardware encoders so the configured bitrate constraints are applied directly to
 * the encoder instance instead of relying only on RTP sender and transport parameters.
 */
internal class RateLimitedVideoEncoderFactory(
    eglContext: EglBase.Context,
    private val limitsProvider: () -> VideoEncodingProfile?,
) : VideoEncoderFactory {
    private val hardwareFactory =
        HardwareVideoEncoderFactory(eglContext, /* enableIntelVp8Encoder = */ true, true)
    private val softwareFactory = SoftwareVideoEncoderFactory()

    override fun createEncoder(info: VideoCodecInfo): VideoEncoder? {
        val hardware = hardwareFactory.createEncoder(info)
            ?.let { RateLimitedVideoEncoder(it, limitsProvider) }
        val software = softwareFactory.createEncoder(info)
        return when {
            hardware != null && software != null -> VideoEncoderFallback(software, hardware)
            hardware != null -> hardware
            else -> software
        }
    }

    override fun getSupportedCodecs(): Array<VideoCodecInfo> {
        val codecs = LinkedHashSet<VideoCodecInfo>()
        codecs.addAll(softwareFactory.supportedCodecs)
        codecs.addAll(hardwareFactory.supportedCodecs)
        return codecs.toTypedArray()
    }
}

private class RateLimitedVideoEncoder(
    private val delegate: VideoEncoder,
    private val limitsProvider: () -> VideoEncodingProfile?,
) : VideoEncoder {
    override fun initEncode(
        settings: VideoEncoder.Settings,
        callback: VideoEncoder.Callback,
    ): VideoCodecStatus {
        val limits = limitsProvider()
        val adjusted = if (limits == null) {
            settings
        } else {
            VideoEncoder.Settings(
                settings.numberOfCores,
                settings.width,
                settings.height,
                ((limits.startBitrateBps + 999) / 1000).coerceAtLeast(1),
                minOf(
                    settings.maxFramerate.takeIf { it > 0 } ?: limits.maxFramerate,
                    limits.maxFramerate,
                ),
                settings.numberOfSimulcastStreams,
                settings.automaticResizeOn,
                settings.capabilities,
            )
        }
        return delegate.initEncode(adjusted, callback)
    }

    override fun release(): VideoCodecStatus = delegate.release()

    override fun encode(
        frame: VideoFrame,
        encodeInfo: VideoEncoder.EncodeInfo,
    ): VideoCodecStatus = delegate.encode(frame, encodeInfo)

    override fun setRateAllocation(
        bitrateAllocation: VideoEncoder.BitrateAllocation,
        frameRate: Int,
    ): VideoCodecStatus {
        val limits = limitsProvider()
        if (limits == null) {
            return delegate.setRateAllocation(bitrateAllocation, frameRate)
        }
        val adjustedAllocation = adjustAllocation(bitrateAllocation, limits)
        val adjustedFrameRate = if (frameRate > 0) {
            minOf(frameRate, limits.maxFramerate)
        } else {
            frameRate
        }
        return delegate.setRateAllocation(adjustedAllocation, adjustedFrameRate)
    }

    override fun setRates(rateControlParameters: VideoEncoder.RateControlParameters): VideoCodecStatus {
        val limits = limitsProvider()
        if (limits == null) {
            return delegate.setRates(rateControlParameters)
        }
        val adjusted = VideoEncoder.RateControlParameters(
            adjustAllocation(rateControlParameters.bitrate, limits),
            if (rateControlParameters.framerateFps > 0.0) {
                minOf(rateControlParameters.framerateFps, limits.maxFramerate.toDouble())
            } else {
                rateControlParameters.framerateFps
            },
        )
        return delegate.setRates(adjusted)
    }

    override fun getScalingSettings(): VideoEncoder.ScalingSettings =
        delegate.scalingSettings

    override fun getImplementationName(): String = delegate.implementationName

    override fun getEncoderInfo(): VideoEncoder.EncoderInfo = delegate.encoderInfo

    override fun getResolutionBitrateLimits(): Array<VideoEncoder.ResolutionBitrateLimits> =
        delegate.resolutionBitrateLimits

    override fun isHardwareEncoder(): Boolean = delegate.isHardwareEncoder

    private fun adjustAllocation(
        allocation: VideoEncoder.BitrateAllocation,
        limits: VideoEncodingProfile,
    ): VideoEncoder.BitrateAllocation {
        val total = allocation.sum
        if (total <= 0) return allocation
        val target = total.coerceIn(limits.minBitrateBps, limits.maxBitrateBps)
        if (target == total) return allocation

        val source = allocation.bitratesBbs
        val scaled = Array(source.size) { index -> IntArray(source[index].size) }
        var assigned = 0
        var largestLayerRow = -1
        var largestLayerColumn = -1
        var largestValue = -1

        for (row in source.indices) {
            for (column in source[row].indices) {
                val value = source[row][column]
                if (value <= 0) continue
                val scaledValue = (value.toLong() * target / total).toInt()
                scaled[row][column] = scaledValue
                assigned += scaledValue
                if (value > largestValue) {
                    largestValue = value
                    largestLayerRow = row
                    largestLayerColumn = column
                }
            }
        }

        val remainder = target - assigned
        if (remainder != 0 && largestLayerRow >= 0 && largestLayerColumn >= 0) {
            scaled[largestLayerRow][largestLayerColumn] =
                (scaled[largestLayerRow][largestLayerColumn] + remainder).coerceAtLeast(0)
        }
        return VideoEncoder.BitrateAllocation(scaled)
    }
}
