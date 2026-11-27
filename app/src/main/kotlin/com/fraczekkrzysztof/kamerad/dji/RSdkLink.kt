package com.fraczekkrzysztof.kamerad.dji

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Sends DJI R SDK frames over a BLE link (0xFFF5 write, 0xFFF4 notifications).
 *
 * Responses are matched to the waiting [request] by sequence number. Everything else (status
 * pushes and requests from the camera, e.g. the connection handshake) is forwarded on [incoming].
 */
class RSdkLink(
    private val send: suspend (ByteArray) -> Unit,
    private val log: (String) -> Unit,
) {
    private data class Pending(val cmdSet: Int, val cmdId: Int, val reply: CompletableDeferred<RSdkFrame>)

    private val accumulators = ConcurrentHashMap<UUID, RSdkFrameAccumulator>()
    private val pending = ConcurrentHashMap<Int, Pending>()
    private val requestMutex = Mutex()
    private val sequence = AtomicInteger(1)
    private val loggedKeys = mutableSetOf<Int>()

    private val channel = Channel<RSdkFrame>(Channel.UNLIMITED)

    /** Non-response frames: status pushes and requests from the camera. */
    val incoming: Channel<RSdkFrame> = channel

    suspend fun onNotification(uuid: UUID, data: ByteArray) {
        val accumulator = accumulators.getOrPut(uuid) { RSdkFrameAccumulator() }
        for (frame in accumulator.accept(data)) handle(frame)
    }

    private suspend fun handle(frame: RSdkFrame) {
        if (frame.isResponse) {
            log("DJI RSDK response ${frame.cmdSet.toString(16)}/${frame.cmdId.toString(16)}: ${frame.payload.toHexString()}")
            val matched = pending.remove(frame.seq)
                ?: pending.entries
                    .firstOrNull { it.value.cmdSet == frame.cmdSet && it.value.cmdId == frame.cmdId }
                    ?.also { pending.remove(it.key) }
                    ?.value
            matched?.reply?.complete(frame)
        } else {
            val key = (frame.cmdSet shl 8) or frame.cmdId
            if (loggedKeys.add(key)) {
                log("DJI RSDK frame ${frame.cmdSet.toString(16)}/${frame.cmdId.toString(16)}: ${frame.payload.toHexString()}")
            }
            channel.send(frame)
        }
    }

    /** Sends a command and waits for the camera's response. */
    suspend fun request(
        cmdSet: Int,
        cmdId: Int,
        payload: ByteArray,
        timeout: Duration = 3.seconds,
        cmdType: Int = DjiRSdk.CmdType.WAIT_RESULT,
    ): RSdkFrame? = requestMutex.withLock {
        val seq = nextSequence()
        val reply = CompletableDeferred<RSdkFrame>()
        pending[seq] = Pending(cmdSet, cmdId, reply)
        try {
            send(DjiRSdk.buildFrame(cmdSet, cmdId, payload, seq, cmdType))
            withTimeoutOrNull(timeout) { reply.await() }
        } finally {
            pending.remove(seq)
        }
    }

    /** Sends a command without waiting for a response. */
    suspend fun send(
        cmdSet: Int,
        cmdId: Int,
        payload: ByteArray,
        cmdType: Int = DjiRSdk.CmdType.WAIT_RESULT,
    ) {
        send(DjiRSdk.buildFrame(cmdSet, cmdId, payload, nextSequence(), cmdType))
    }

    /** Answers a request from the camera, reusing its sequence number. */
    suspend fun respond(request: RSdkFrame, payload: ByteArray) {
        send(DjiRSdk.buildFrame(request.cmdSet, request.cmdId, payload, request.seq, DjiRSdk.CmdType.ACK_NO_RESPONSE))
    }

    private fun nextSequence(): Int {
        while (true) {
            val current = sequence.get()
            val next = if (current >= 0xFFFE) 1 else current + 1
            if (sequence.compareAndSet(current, next)) return current
        }
    }
}
