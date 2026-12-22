package dev.gwunderlabs.workerkt.ktor

import dev.gwunderlabs.workerkt.WebSocket
import dev.gwunderlabs.workerkt.WebSocketClose
import dev.gwunderlabs.workerkt.WebSocketEvent
import dev.gwunderlabs.workerkt.WebSocketMessage
import io.ktor.http.content.OutgoingContent
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.InternalAPI
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.RawWebSocket
import io.ktor.websocket.readReason
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Connects Ktor's end of a WebSocket, which reads and writes the bytes of the protocol, to the
 * runtime's, which only knows messages. Ktor's own implementation plays the client in between.
 */
@OptIn(InternalAPI::class)
internal suspend fun bridgeWebSocket(
    upgrade: OutgoingContent.ProtocolUpgrade,
    socket: WebSocket,
    events: Flow<WebSocketEvent>,
    context: CoroutineContext,
) = coroutineScope {
    val toKtor = ByteChannel(autoFlush = true)
    val fromKtor = ByteChannel(autoFlush = true)
    val session = upgrade.upgrade(toKtor, fromKtor, context, context)
    val peer = RawWebSocket(fromKtor, toKtor, masking = true, coroutineContext = coroutineContext)

    val incoming = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            events.collect { event ->
                peer.send(
                    when (event) {
                        is WebSocketMessage.Text -> Frame.Text(event.text)
                        is WebSocketMessage.Binary -> Frame.Binary(true, event.bytes)
                        is WebSocketClose -> event.toFrame()
                    },
                )
            }
        } catch (e: Throwable) {
            session.cancel("The WebSocket failed", e)
        }
    }

    var message = byteArrayOf()
    var close = CloseReason(CloseReason.Codes.NORMAL, "")
    for (frame in peer.incoming) {
        when (frame) {
            // The runtime answers the client's pings and has no way to send any, so Ktor's end here.
            is Frame.Ping -> peer.send(Frame.Pong(frame.data))
            is Frame.Pong -> {}
            is Frame.Close -> {
                close = frame.readReason() ?: close
                break
            }
            is Frame.Text, is Frame.Binary -> {
                message += frame.data
                if (frame.fin) {
                    if (frame is Frame.Text) socket.send(message.decodeToString()) else socket.send(message)
                    message = byteArrayOf()
                }
            }
        }
    }
    try {
        socket.close(close.code.toInt(), close.message)
    } catch (_: Throwable) {
        // The client was faster.
    }
    session.join()
    incoming.cancel()
    peer.cancel()
}

/** The codes for "no code" and "connection lost" only exist locally and must not be sent. */
private fun WebSocketClose.toFrame(): Frame =
    if (code == 1005 || code == 1006) Frame.Close() else Frame.Close(CloseReason(code.toShort(), reason))
