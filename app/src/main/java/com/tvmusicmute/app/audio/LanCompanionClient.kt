package com.tvmusicmute.app.audio

import android.util.Log
import com.tvmusicmute.app.data.LanStatus
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * WebSocket binary client for Mode 3 (LAN PC companion server running Demucs / MDX-Net / DSP).
 *
 * Binary frame format (little-endian):
 *   [0..3]  ASCII magic "TMM1"
 *   [4..7]  uint32 sequence number
 *   [8..11] uint32 sample rate (e.g. 48000 / 24000)
 *   [12..13] uint16 channels (2 = stereo)
 *   [14..15] uint16 reserved (0)
 *   [16..]  interleaved PCM16 samples
 */
class LanCompanionClient(
    private val onStatusChanged: (status: LanStatus, backend: String, latencyMs: Int, error: String?) -> Unit,
    private val onProcessedAudio: (pcmStereo: ShortArray, frames: Int) -> Unit
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(10, TimeUnit.SECONDS)
        .build()

    private var webSocket: WebSocket? = null
    private val connected = AtomicBoolean(false)
    private val seqCounter = AtomicInteger(0)
    private val sendTimestamps = ConcurrentHashMap<Int, Long>()
    @Volatile
    private var backendName: String = ""
    @Volatile
    private var lastLatencyMs: Int = 0

    fun isConnected(): Boolean = connected.get()

    fun connect(serverUrl: String, sampleRate: Int, isolationStrength: Float) {
        disconnect()
        val normalized = normalizeUrl(serverUrl)
        onStatusChanged(LanStatus.CONNECTING, "", 0, null)

        val request = try {
            Request.Builder().url(normalized).build()
        } catch (e: Exception) {
            onStatusChanged(LanStatus.ERROR, "", 0, "Неверный URL: ${e.message}")
            return
        }

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                connected.set(true)
                backendName = ""
                val hello = JSONObject()
                    .put("type", "config")
                    .put("sample_rate", sampleRate)
                    .put("channels", 2)
                    .put("strength", isolationStrength.toDouble())
                webSocket.send(hello.toString())
                onStatusChanged(LanStatus.CONNECTED, backendName, lastLatencyMs, null)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    when (json.optString("type")) {
                        "ready", "status" -> {
                            backendName = json.optString("backend", backendName)
                            onStatusChanged(LanStatus.CONNECTED, backendName, lastLatencyMs, null)
                        }
                        "error" -> {
                            val msg = json.optString("message", "Ошибка сервера")
                            onStatusChanged(LanStatus.ERROR, backendName, lastLatencyMs, msg)
                        }
                    }
                } catch (_: Exception) {
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val raw = bytes.toByteArray()
                if (raw.size <= HEADER_SIZE) return
                if (raw[0] != 'T'.code.toByte() ||
                    raw[1] != 'M'.code.toByte() ||
                    raw[2] != 'M'.code.toByte() ||
                    raw[3] != '1'.code.toByte()
                ) {
                    return
                }

                val header = ByteBuffer.wrap(raw, 0, HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
                header.position(4)
                val seq = header.int
                val sentAt = sendTimestamps.remove(seq)
                if (sentAt != null) {
                    val rtt = (System.currentTimeMillis() - sentAt).toInt().coerceIn(0, 9999)
                    lastLatencyMs = if (lastLatencyMs == 0) rtt else ((lastLatencyMs * 3 + rtt) / 4)
                    onStatusChanged(LanStatus.CONNECTED, backendName, lastLatencyMs, null)
                }

                val payloadBytes = raw.size - HEADER_SIZE
                val sampleCount = payloadBytes / 2
                if (sampleCount <= 0) return

                val pcmBuf = ByteBuffer.wrap(raw, HEADER_SIZE, sampleCount * 2)
                    .order(ByteOrder.LITTLE_ENDIAN)
                val samples = ShortArray(sampleCount)
                pcmBuf.asShortBuffer().get(samples)
                onProcessedAudio(samples, sampleCount / 2)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                connected.set(false)
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                connected.set(false)
                onStatusChanged(LanStatus.DISCONNECTED, backendName, lastLatencyMs, null)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                connected.set(false)
                Log.w(TAG, "LAN server error: ${t.message}")
                onStatusChanged(LanStatus.ERROR, "", 0, t.message ?: "Нет связи с ПК-сервером")
            }
        })
    }

    fun sendStereoPcm16(pcm: ShortArray, frames: Int, sampleRate: Int): Boolean {
        val ws = webSocket ?: return false
        if (!connected.get()) return false
        if (frames <= 0) return false

        // Guard against runaway outbound queue on slow Wi-Fi
        if (ws.queueSize() > 262_144L) {
            return false
        }

        val sampleCount = frames * 2
        val byteLen = HEADER_SIZE + sampleCount * 2
        val packet = ByteBuffer.allocate(byteLen).order(ByteOrder.LITTLE_ENDIAN)
        val seq = seqCounter.incrementAndGet()
        packet.put('T'.code.toByte())
        packet.put('M'.code.toByte())
        packet.put('M'.code.toByte())
        packet.put('1'.code.toByte())
        packet.putInt(seq)
        packet.putInt(sampleRate)
        packet.putShort(2)
        packet.putShort(0)
        for (i in 0 until sampleCount) {
            packet.putShort(pcm[i])
        }

        sendTimestamps[seq] = System.currentTimeMillis()
        if (sendTimestamps.size > 64) {
            val oldest = sendTimestamps.keys().toList().minOrNull()
            if (oldest != null) sendTimestamps.remove(oldest)
        }

        return ws.send(packet.array().toByteString())
    }

    fun disconnect() {
        connected.set(false)
        sendTimestamps.clear()
        val ws = webSocket
        webSocket = null
        try {
            ws?.close(1000, "stopped")
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val TAG = "LanCompanionClient"
        private const val HEADER_SIZE = 16

        fun normalizeUrl(raw: String): String {
            val trimmed = raw.trim()
            return when {
                trimmed.startsWith("ws://") || trimmed.startsWith("wss://") -> trimmed
                trimmed.startsWith("http://") -> "ws://" + trimmed.removePrefix("http://")
                trimmed.startsWith("https://") -> "wss://" + trimmed.removePrefix("https://")
                else -> "ws://$trimmed"
            }
        }

        fun testConnection(serverUrl: String, onResult: (ok: Boolean, message: String) -> Unit) {
            val normalized = normalizeUrl(serverUrl)
            val testClient = OkHttpClient.Builder()
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(3, TimeUnit.SECONDS)
                .build()
            val req = try {
                Request.Builder().url(normalized).build()
            } catch (e: Exception) {
                onResult(false, "Неверный адрес: ${e.message}")
                return
            }

            val done = AtomicBoolean(false)
            testClient.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(JSONObject().put("type", "ping").toString())
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (done.compareAndSet(false, true)) {
                        val info = try {
                            val j = JSONObject(text)
                            val backend = j.optString("backend", "OK")
                            "Подключено ($backend)"
                        } catch (_: Exception) {
                            "Подключено"
                        }
                        onResult(true, info)
                        webSocket.close(1000, "test")
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (done.compareAndSet(false, true)) {
                        onResult(false, t.message ?: "Не удалось подключиться")
                    }
                }
            })
        }
    }
}
