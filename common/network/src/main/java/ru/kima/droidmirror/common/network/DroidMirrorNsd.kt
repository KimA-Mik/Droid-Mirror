package ru.kima.droidmirror.common.network

/**
 * DNS-SD service metadata for Droid Mirror hosts.
 */
object DroidMirrorNsd {
    const val SERVICE_TYPE = "_droidmirror._tcp."
    const val ATTRIBUTE_DEVICE_ID = "deviceId"
    const val ATTRIBUTE_DEVICE_NAME = "deviceName"
    const val ATTRIBUTE_PROTOCOL_VERSION = "protocolVersion"
}

class NsdException(
    message: String,
    val errorCode: Int? = null,
    cause: Throwable? = null,
) : Exception(message, cause)
