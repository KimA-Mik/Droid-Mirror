package ru.kima.droidmirror.common.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.kima.droidmirror.common.protocol.ProtocolCodec
import ru.kima.droidmirror.common.protocol.ProtocolEnvelope
import ru.kima.droidmirror.common.protocol.ProtocolException
import ru.kima.droidmirror.common.protocol.SignalingMessage
import java.io.Closeable

sealed interface SignalingClientState {
    data object Disconnected : SignalingClientState
    data object Connecting : SignalingClientState
    data object Connected : SignalingClientState
    data class Failed(
        val message: String,
        val cause: Throwable? = null,
    ) : SignalingClientState
}

class SignalingClientException(message: String, cause: Throwable? = null) :
    Exception(message, cause)

/**
 * Ktor OkHttp WebSocket client for the signaling channel.
 *
 * Decoded envelopes are delivered through [incoming]. Protocol errors are reported through
 * [protocolErrors] without tearing down the connection, except when the transport itself fails.
 */
class SignalingClient(
    private val codec: ProtocolCodec = ProtocolCodec(),
    client: HttpClient? = null,
) : Closeable {
    private val httpClient: HttpClient = client ?: createDefaultHttpClient()
    private val ownsHttpClient: Boolean = client == null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val operationMutex = Mutex()
    private val sendMutex = Mutex()
    private val incomingChannel = Channel<ProtocolEnvelope<SignalingMessage>>(Channel.BUFFERED)

    private val _state = MutableStateFlow<SignalingClientState>(SignalingClientState.Disconnected)
    val state: StateFlow<SignalingClientState> = _state.asStateFlow()

    private val _protocolErrors = MutableSharedFlow<ProtocolException>(extraBufferCapacity = 16)
    val protocolErrors: SharedFlow<ProtocolException> = _protocolErrors.asSharedFlow()

    val incoming: Flow<ProtocolEnvelope<SignalingMessage>> = incomingChannel.receiveAsFlow()

    private var session: DefaultClientWebSocketSession? = null
    private var receiveJob: Job? = null
    private var closed = false

    suspend fun connect(host: String, port: Int) {
        connect(SignalingEndpoint.webSocketUrl(host, port))
    }

    suspend fun connect(url: String) {
        operationMutex.withLock {
            check(!closed) { "SignalingClient is closed" }
            disconnectLocked()

            _state.value = SignalingClientState.Connecting
            val newSession = try {
                httpClient.webSocketSession(urlString = url)
            } catch (cancelled: CancellationException) {
                _state.value = SignalingClientState.Disconnected
                throw cancelled
            } catch (cause: Throwable) {
                _state.value = SignalingClientState.Failed(
                    message = cause.message ?: "Unable to connect to $url",
                    cause = cause,
                )
                throw SignalingClientException("Unable to connect to $url", cause)
            }

            session = newSession
            _state.value = SignalingClientState.Connected
            receiveJob = scope.launch { receiveLoop(newSession) }
        }
    }

    suspend fun send(envelope: ProtocolEnvelope<SignalingMessage>) {
        val currentSession = session
            ?: throw SignalingClientException("Signaling client is not connected")
        val bytes = codec.encode(envelope)
        sendMutex.withLock {
            try {
                currentSession.outgoing.send(Frame.Binary(true, bytes))
            } catch (cause: Throwable) {
                if (cause is CancellationException) throw cause
                failSession(currentSession, cause)
                throw SignalingClientException("Unable to send signaling message", cause)
            }
        }
    }

    suspend fun send(message: SignalingMessage) {
        send(ProtocolEnvelope(payload = message))
    }

    suspend fun disconnect(reason: String = "Client disconnected") {
        operationMutex.withLock {
            disconnectLocked(reason)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        session = null
        receiveJob = null
        scope.cancel()
        incomingChannel.close()
        if (ownsHttpClient) {
            runCatching { httpClient.close() }
        }
        _state.value = SignalingClientState.Disconnected
    }

    private suspend fun disconnectLocked(reason: String = "Client disconnected") {
        val currentSession = session
        session = null
        receiveJob?.cancel()
        receiveJob = null

        if (currentSession != null) {
            runCatching {
                currentSession.close(CloseReason(CloseReason.Codes.NORMAL, reason))
            }
        }

        _state.value = SignalingClientState.Disconnected
    }

    private suspend fun receiveLoop(ws: DefaultClientWebSocketSession) {
        try {
            for (frame in ws.incoming) {
                when (frame) {
                    is Frame.Binary -> {
                        val raw = frame.readBytes()
                        try {
                            incomingChannel.send(codec.decode(raw))
                        } catch (error: ProtocolException) {
                            _protocolErrors.emit(error)
                        }
                    }

                    is Frame.Text -> {
                        _protocolErrors.emit(
                            ProtocolException.MalformedMessage(
                                "Text signaling frames are not supported",
                            ),
                        )
                    }

                    is Frame.Close -> break
                    else -> Unit
                }
            }

            if (session === ws) {
                session = null
                _state.value = SignalingClientState.Disconnected
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (cause: Throwable) {
            if (session === ws) {
                session = null
                _state.value = SignalingClientState.Failed(
                    message = cause.message ?: "Signaling connection lost",
                    cause = cause,
                )
            }
        }
    }

    private fun failSession(ws: DefaultClientWebSocketSession, cause: Throwable) {
        if (session === ws) {
            session = null
            _state.value = SignalingClientState.Failed(
                message = cause.message ?: "Signaling connection failed",
                cause = cause,
            )
        }
    }

    companion object {
        private fun createDefaultHttpClient(): HttpClient = HttpClient(OkHttp) {
            install(WebSockets) {
                pingIntervalMillis = 15_000L
            }
        }
    }
}
