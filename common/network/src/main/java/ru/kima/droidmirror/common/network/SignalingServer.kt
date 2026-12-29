package ru.kima.droidmirror.common.network

import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import io.ktor.websocket.readReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ru.kima.droidmirror.common.protocol.DisconnectReason
import ru.kima.droidmirror.common.protocol.ProtocolCodec
import ru.kima.droidmirror.common.protocol.ProtocolEnvelope
import ru.kima.droidmirror.common.protocol.ProtocolException
import ru.kima.droidmirror.common.protocol.SignalingError
import ru.kima.droidmirror.common.protocol.SignalingErrorCode
import ru.kima.droidmirror.common.protocol.SignalingMessage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

enum class SignalingServerState {
    STOPPED,
    STARTING,
    RUNNING,
    STOPPING,
    FAILED,
}

sealed interface SignalingServerEvent {
    data class ClientConnected(val clientId: String) : SignalingServerEvent
    data class MessageReceived(
        val clientId: String,
        val envelope: ProtocolEnvelope<SignalingMessage>,
    ) : SignalingServerEvent

    data class ProtocolError(
        val clientId: String,
        val error: ProtocolException,
    ) : SignalingServerEvent

    data class ClientDisconnected(
        val clientId: String,
        val reason: String? = null,
    ) : SignalingServerEvent
}

class SignalingServerException(message: String, cause: Throwable? = null) :
    Exception(message, cause)

/**
 * Embedded Ktor CIO WebSocket signaling server.
 *
 * Each connected viewer gets a generated [clientId]. Incoming messages are decoded with
 * [ProtocolCodec] and exposed through [events] as typed [SignalingServerEvent] values.
 */
class SignalingServer(
    private val port: Int,
    private val host: String = "0.0.0.0",
    private val codec: ProtocolCodec = ProtocolCodec(),
    private val pingPeriodMillis: Long = 15_000L,
    private val timeoutMillis: Long = 30_000L,
) {
    private val lifecycleMutex = Mutex()
    private val connections = ConcurrentHashMap<String, ServerConnection>()
    private val clientSequence = AtomicLong(0L)
    private val eventChannel = Channel<SignalingServerEvent>(Channel.BUFFERED)

    val events: Flow<SignalingServerEvent> = eventChannel.receiveAsFlow()

    private val _state = MutableStateFlow(SignalingServerState.STOPPED)
    val state: StateFlow<SignalingServerState> = _state.asStateFlow()

    private var engine: EmbeddedServer<*, *>? = null

    val activeClientIds: Set<String>
        get() = connections.keys.toSet()

    suspend fun start() {
        lifecycleMutex.withLock {
            if (engine != null) return

            require(port in 1..65535) { "Port must be in 1..65535, was $port" }
            _state.value = SignalingServerState.STARTING

            val newEngine = embeddedServer(
                factory = CIO,
                port = port,
                host = host,
            ) {
                install(WebSockets) {
                    pingPeriodMillis = this@SignalingServer.pingPeriodMillis
                    timeoutMillis = this@SignalingServer.timeoutMillis
                    maxFrameSize = MAX_SIGNALING_FRAME_BYTES
                    masking = false
                }
                routing {
                    webSocket(SignalingEndpoint.WEBSOCKET_PATH) {
                        handleSession(this)
                    }
                }
            }

            try {
                newEngine.startSuspend(wait = false)
                engine = newEngine
                _state.value = SignalingServerState.RUNNING
            } catch (cancelled: CancellationException) {
                _state.value = SignalingServerState.STOPPED
                throw cancelled
            } catch (cause: Throwable) {
                _state.value = SignalingServerState.FAILED
                throw SignalingServerException(
                    "Unable to start signaling server on $host:$port",
                    cause
                )
            }
        }
    }

    suspend fun stop() {
        lifecycleMutex.withLock {
            val currentEngine = engine
            if (currentEngine == null) {
                _state.value = SignalingServerState.STOPPED
                return
            }

            engine = null
            _state.value = SignalingServerState.STOPPING

            val activeConnections = connections.values.toList()
            connections.clear()
            activeConnections.forEach { connection ->
                connection.closeNormally("Server stopped")
            }

            runCatching {
                currentEngine.stopSuspend(gracePeriodMillis = 500L, timeoutMillis = 1_500L)
            }

            _state.value = SignalingServerState.STOPPED
        }
    }

    suspend fun send(
        clientId: String,
        envelope: ProtocolEnvelope<SignalingMessage>,
    ): Boolean {
        val connection = connections[clientId] ?: return false
        return connection.send(envelope)
    }

    suspend fun send(clientId: String, message: SignalingMessage): Boolean =
        send(clientId, ProtocolEnvelope(payload = message))

    suspend fun disconnectClient(
        clientId: String,
        reason: DisconnectReason = DisconnectReason.HOST_STOPPED,
        message: String? = null,
    ): Boolean {
        val connection = connections[clientId] ?: return false
        val sent = connection.send(
            ProtocolEnvelope(
                payload = ru.kima.droidmirror.common.protocol.Disconnect(
                    reason = reason,
                    message = message,
                ),
            ),
        )
        connection.closeNormally(message ?: "Server disconnected client")
        return sent
    }

    private suspend fun handleSession(session: DefaultWebSocketServerSession) {
        val clientId = "client-${clientSequence.incrementAndGet()}"
        val connection = ServerConnection(clientId, session, codec)
        connections[clientId] = connection
        eventChannel.send(SignalingServerEvent.ClientConnected(clientId))

        var disconnectReason: String? = null
        try {
            for (frame in session.incoming) {
                when (frame) {
                    is Frame.Binary -> {
                        val raw = frame.readBytes()
                        val envelope = try {
                            codec.decode(raw)
                        } catch (error: ProtocolException) {
                            handleProtocolError(connection, error)
                            null
                        }
                        if (envelope != null) {
                            eventChannel.send(
                                SignalingServerEvent.MessageReceived(clientId, envelope),
                            )
                        }
                    }

                    is Frame.Text -> {
                        handleProtocolError(
                            connection,
                            ProtocolException.MalformedMessage(
                                "Text signaling frames are not supported",
                            ),
                        )
                    }

                    is Frame.Close -> {
                        disconnectReason = frame.readReason()?.message ?: "Peer closed connection"
                        break
                    }

                    else -> Unit
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (cause: Throwable) {
            disconnectReason = cause.message ?: cause::class.simpleName
        } finally {
            connections.remove(clientId, connection)
            withContext(NonCancellable) {
                eventChannel.trySend(
                    SignalingServerEvent.ClientDisconnected(clientId, disconnectReason),
                )
            }
        }
    }

    private suspend fun handleProtocolError(
        connection: ServerConnection,
        error: ProtocolException,
    ) {
        eventChannel.send(SignalingServerEvent.ProtocolError(connection.clientId, error))

        val code = when (error) {
            is ProtocolException.UnsupportedVersion -> SignalingErrorCode.UNSUPPORTED_PROTOCOL_VERSION
            else -> SignalingErrorCode.INVALID_MESSAGE
        }
        connection.send(
            ProtocolEnvelope(
                payload = SignalingError(
                    code = code,
                    message = error.message ?: "Protocol error",
                    retryable = false,
                ),
            ),
        )

        if (error is ProtocolException.UnsupportedVersion) {
            connection.closeWith(
                CloseReason(CloseReason.Codes.PROTOCOL_ERROR, "Unsupported protocol version"),
            )
        }
    }

    private class ServerConnection(
        val clientId: String,
        private val session: DefaultWebSocketServerSession,
        private val codec: ProtocolCodec,
    ) {
        private val sendMutex = Mutex()

        suspend fun send(envelope: ProtocolEnvelope<SignalingMessage>): Boolean {
            return try {
                val bytes = codec.encode(envelope)
                sendMutex.withLock {
                    session.outgoing.send(Frame.Binary(true, bytes))
                }
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                false
            }
        }

        suspend fun closeNormally(reason: String) {
            closeWith(CloseReason(CloseReason.Codes.NORMAL, reason))
        }

        suspend fun closeWith(reason: CloseReason) {
            runCatching {
                sendMutex.withLock {
                    session.close(reason)
                }
            }
        }
    }

    private companion object {
        const val MAX_SIGNALING_FRAME_BYTES = 256L * 1024L
    }
}
