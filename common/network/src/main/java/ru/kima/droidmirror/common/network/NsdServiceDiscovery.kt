package ru.kima.droidmirror.common.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

data class DiscoveredService(
    val serviceName: String,
    val host: String,
    val port: Int,
    val attributes: Map<String, String> = emptyMap(),
)

sealed interface NsdDiscoveryState {
    data object Stopped : NsdDiscoveryState
    data object Discovering : NsdDiscoveryState
    data class Failed(
        val errorCode: Int,
        val message: String,
    ) : NsdDiscoveryState
}

data class NsdDiscoveryError(
    val errorCode: Int,
    val message: String,
    val serviceName: String? = null,
)

/**
 * Discovers Droid Mirror hosts advertised through Android NSD/mDNS.
 */
class NsdServiceDiscovery(context: Context) {
    private val applicationContext = context.applicationContext
    private val nsdManager = applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
        ?: throw NsdException("NSD service is not available")
    private val wifiManager = applicationContext.getSystemService(WifiManager::class.java)
    private val resolvingServices = ConcurrentHashMap.newKeySet<String>()

    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    private val _services = MutableStateFlow<List<DiscoveredService>>(emptyList())
    val services: StateFlow<List<DiscoveredService>> = _services.asStateFlow()

    private val _state = MutableStateFlow<NsdDiscoveryState>(NsdDiscoveryState.Stopped)
    val state: StateFlow<NsdDiscoveryState> = _state.asStateFlow()

    private val _errors = MutableSharedFlow<NsdDiscoveryError>(extraBufferCapacity = 16)
    val errors: SharedFlow<NsdDiscoveryError> = _errors.asSharedFlow()

    @Suppress("DEPRECATION")
    suspend fun start() {
        withContext(Dispatchers.Main.immediate) {
            if (discoveryListener != null) return@withContext

            acquireMulticastLock()
            resolvingServices.clear()
            _services.value = emptyList()

            val listener = DiscoveryListenerImpl()
            discoveryListener = listener
            _state.value = NsdDiscoveryState.Discovering

            try {
                nsdManager.discoverServices(
                    DroidMirrorNsd.SERVICE_TYPE,
                    NsdManager.PROTOCOL_DNS_SD,
                    listener,
                )
            } catch (cause: Throwable) {
                discoveryListener = null
                releaseMulticastLock()
                val message = cause.message ?: "Unable to start NSD discovery"
                _state.value = NsdDiscoveryState.Failed(
                    errorCode = NsdManager.FAILURE_INTERNAL_ERROR,
                    message = message,
                )
                _errors.tryEmit(
                    NsdDiscoveryError(
                        errorCode = NsdManager.FAILURE_INTERNAL_ERROR,
                        message = message,
                    ),
                )
                throw NsdException(message, cause = cause)
            }
        }
    }

    @Suppress("DEPRECATION")
    suspend fun stop() {
        withContext(Dispatchers.Main.immediate) {
            val listener = discoveryListener ?: return@withContext
            discoveryListener = null
            resolvingServices.clear()
            runCatching { nsdManager.stopServiceDiscovery(listener) }
            _services.value = emptyList()
            releaseMulticastLock()
            _state.value = NsdDiscoveryState.Stopped
        }
    }

    @Suppress("DEPRECATION")
    private inner class DiscoveryListenerImpl : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(regType: String) {
            if (discoveryListener !== this) return
            _state.value = NsdDiscoveryState.Discovering
        }

        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            if (discoveryListener !== this) return
            val serviceName = serviceInfo.serviceName ?: return
            if (!resolvingServices.add(serviceName)) return

            val resolveListener = ResolveListenerImpl(serviceName)
            try {
                nsdManager.resolveService(serviceInfo, resolveListener)
            } catch (cause: Throwable) {
                resolvingServices.remove(serviceName)
                _errors.tryEmit(
                    NsdDiscoveryError(
                        errorCode = NsdManager.FAILURE_INTERNAL_ERROR,
                        message = cause.message ?: "Unable to resolve $serviceName",
                        serviceName = serviceName,
                    ),
                )
            }
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            if (discoveryListener !== this) return
            val serviceName = serviceInfo.serviceName ?: return
            resolvingServices.remove(serviceName)
            _services.update { services ->
                services.filterNot { it.serviceName == serviceName }
            }
        }

        override fun onDiscoveryStopped(serviceType: String) {
            if (discoveryListener !== this) return
            _state.value = NsdDiscoveryState.Stopped
        }

        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            if (discoveryListener !== this) return
            discoveryListener = null
            releaseMulticastLock()
            val message = "NSD discovery failed with error $errorCode"
            _state.value = NsdDiscoveryState.Failed(errorCode, message)
            _errors.tryEmit(NsdDiscoveryError(errorCode, message))
        }

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
            if (discoveryListener !== this) return
            val message = "NSD stop discovery failed with error $errorCode"
            _errors.tryEmit(NsdDiscoveryError(errorCode, message))
        }
    }

    @Suppress("DEPRECATION")
    private inner class ResolveListenerImpl(
        private val requestedServiceName: String,
    ) : NsdManager.ResolveListener {
        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
            resolvingServices.remove(requestedServiceName)
            if (discoveryListener == null) return
            _errors.tryEmit(
                NsdDiscoveryError(
                    errorCode = errorCode,
                    message = "Unable to resolve $requestedServiceName: error $errorCode",
                    serviceName = requestedServiceName,
                ),
            )
        }

        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
            if (!resolvingServices.remove(requestedServiceName)) return
            if (discoveryListener == null) return

            val host = serviceInfo.host?.hostAddress ?: return
            val attributes = serviceInfo.attributes.orEmpty().mapValues { (_, value) ->
                value.toString(Charsets.UTF_8)
            }
            val discovered = DiscoveredService(
                serviceName = serviceInfo.serviceName ?: requestedServiceName,
                host = host,
                port = serviceInfo.port,
                attributes = attributes,
            )
            _services.update { current ->
                (current.filterNot { it.serviceName == discovered.serviceName } + discovered)
                    .sortedBy { it.serviceName.lowercase() }
            }
        }
    }

    private fun acquireMulticastLock() {
        if (multicastLock != null) return
        val manager = wifiManager ?: return
        val lock = manager.createMulticastLock("DroidMirrorNsd").apply {
            setReferenceCounted(false)
        }
        runCatching { lock.acquire() }
        multicastLock = lock
    }

    private fun releaseMulticastLock() {
        val lock = multicastLock ?: return
        multicastLock = null
        runCatching { if (lock.isHeld) lock.release() }
    }
}
