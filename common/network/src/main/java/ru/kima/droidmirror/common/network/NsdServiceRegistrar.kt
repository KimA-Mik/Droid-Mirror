package ru.kima.droidmirror.common.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed interface NsdRegistrationState {
    data object Idle : NsdRegistrationState
    data object Registering : NsdRegistrationState
    data class Registered(val serviceInfo: NsdServiceInfo) : NsdRegistrationState
    data class Failed(
        val errorCode: Int,
        val message: String,
    ) : NsdRegistrationState
}

/**
 * Registers the host signaling endpoint with Android NSD/mDNS.
 */
class NsdServiceRegistrar(context: Context) {
    private val applicationContext = context.applicationContext
    private val nsdManager = applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
        ?: throw NsdException("NSD service is not available")
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()

    private var registrationListener: NsdManager.RegistrationListener? = null

    private val _state = MutableStateFlow<NsdRegistrationState>(NsdRegistrationState.Idle)
    val state: StateFlow<NsdRegistrationState> = _state.asStateFlow()

    /**
     * Registers [serviceName] on [port] and suspends until Android reports the registration.
     * The returned [NsdServiceInfo] may contain a renamed service if the requested name was taken.
     */
    @Suppress("DEPRECATION")
    suspend fun register(
        serviceName: String,
        port: Int,
        attributes: Map<String, String> = emptyMap(),
    ): NsdServiceInfo {
        require(serviceName.isNotBlank()) { "Service name must not be blank" }
        require(port in 1..65535) { "Port must be in 1..65535, was $port" }

        return withContext(Dispatchers.Main.immediate) {
            unregisterInternal()

            val serviceInfo = NsdServiceInfo().apply {
                this.serviceName = serviceName
                this.serviceType = DroidMirrorNsd.SERVICE_TYPE
                this.port = port
                attributes.forEach { (key, value) ->
                    setAttribute(key, value)
                }
            }

            suspendCancellableCoroutine { continuation ->
                lateinit var listener: NsdManager.RegistrationListener
                listener = object : NsdManager.RegistrationListener {
                    override fun onServiceRegistered(registeredInfo: NsdServiceInfo) {
                        val isActive = synchronized(lock) {
                            registrationListener === listener
                        }
                        if (!isActive) return

                        _state.value = NsdRegistrationState.Registered(registeredInfo)
                        if (continuation.isActive) {
                            continuation.resume(registeredInfo)
                        }
                    }

                    override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        val isActive = synchronized(lock) {
                            if (registrationListener === listener) {
                                registrationListener = null
                                true
                            } else {
                                false
                            }
                        }
                        if (!isActive) return

                        val message = "NSD registration failed with error $errorCode"
                        _state.value = NsdRegistrationState.Failed(errorCode, message)
                        if (continuation.isActive) {
                            continuation.resumeWithException(
                                NsdException(message, errorCode = errorCode),
                            )
                        }
                    }

                    override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                        val isActive = synchronized(lock) {
                            if (registrationListener === listener) {
                                registrationListener = null
                                true
                            } else {
                                false
                            }
                        }
                        if (isActive) {
                            _state.value = NsdRegistrationState.Idle
                        }
                    }

                    override fun onUnregistrationFailed(
                        serviceInfo: NsdServiceInfo,
                        errorCode: Int
                    ) {
                        synchronized(lock) {
                            if (registrationListener === listener) {
                                registrationListener = null
                            }
                        }
                        _state.value = NsdRegistrationState.Failed(
                            errorCode = errorCode,
                            message = "NSD unregistration failed with error $errorCode",
                        )
                    }
                }

                synchronized(lock) { registrationListener = listener }
                _state.value = NsdRegistrationState.Registering

                try {
                    nsdManager.registerService(
                        serviceInfo,
                        NsdManager.PROTOCOL_DNS_SD,
                        listener,
                    )
                } catch (cause: Throwable) {
                    synchronized(lock) {
                        if (registrationListener === listener) {
                            registrationListener = null
                        }
                    }
                    val wrapped = NsdException("Unable to register NSD service", cause = cause)
                    _state.value = NsdRegistrationState.Failed(
                        errorCode = NsdManager.FAILURE_INTERNAL_ERROR,
                        message = wrapped.message ?: "Unable to register NSD service",
                    )
                    if (continuation.isActive) {
                        continuation.resumeWithException(wrapped)
                    }
                }

                continuation.invokeOnCancellation {
                    mainHandler.post {
                        val shouldUnregister = synchronized(lock) {
                            if (registrationListener === listener) {
                                registrationListener = null
                                true
                            } else {
                                false
                            }
                        }
                        if (shouldUnregister) {
                            runCatching { nsdManager.unregisterService(listener) }
                            _state.value = NsdRegistrationState.Idle
                        }
                    }
                }
            }
        }
    }

    suspend fun unregister() {
        withContext(Dispatchers.Main.immediate) {
            unregisterInternal()
        }
    }

    @Suppress("DEPRECATION")
    private fun unregisterInternal() {
        val listener = synchronized(lock) {
            registrationListener.also { registrationListener = null }
        } ?: run {
            if (_state.value !is NsdRegistrationState.Registering) {
                _state.value = NsdRegistrationState.Idle
            }
            return
        }

        val result = runCatching { nsdManager.unregisterService(listener) }
        _state.value = NsdRegistrationState.Idle
        result.onFailure {
            _state.value = NsdRegistrationState.Failed(
                errorCode = NsdManager.FAILURE_INTERNAL_ERROR,
                message = it.message ?: "Unable to unregister NSD service",
            )
        }
    }
}
