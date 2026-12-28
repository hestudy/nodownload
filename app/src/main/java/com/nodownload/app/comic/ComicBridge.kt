package com.nodownload.app.comic

import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.WebExtension
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Bidirectional GeckoView WebExtension bridge for on-demand comic DOM scanning
 * and live `<canvas>` panel capture (e.g. scrambled webtoons).
 *
 * Connects to `background.js` via runtime-level native messaging (`connectNative("comic")`),
 * which relays commands to the matching tab's `comic_content.js` content script port.
 */
class ComicBridge {

    interface CanvasCaptureListener {
        suspend fun onPage(payload: CanvasPagePayload)
        suspend fun onDone(capturedCount: Int, failedCount: Int)
        suspend fun onError(message: String)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var runtimePort: WebExtension.Port? = null
    private val pendingScans = ConcurrentHashMap<String, CompletableDeferred<ComicScanResult>>()
    private val activeCaptures = ConcurrentHashMap<String, CanvasCaptureListener>()

    fun createRuntimeDelegate(): WebExtension.MessageDelegate {
        return object : WebExtension.MessageDelegate {
            override fun onConnect(port: WebExtension.Port) {
                runtimePort = port
                Log.i(TAG, "Comic runtime native port connected")
                port.setDelegate(object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                        val json = message as? JSONObject ?: return
                        handleIncomingMessage(port, json)
                    }

                    override fun onDisconnect(port: WebExtension.Port) {
                        if (runtimePort === port) {
                            runtimePort = null
                        }
                        Log.i(TAG, "Comic runtime native port disconnected")
                    }
                })
            }
        }
    }

    fun isConnected(): Boolean = runtimePort != null

    suspend fun scanActivePage(targetUrl: String, timeoutMs: Long = 10_000L): Result<ComicScanResult> {
        val port = runtimePort
            ?: return Result.failure(IllegalStateException("扩展通道尚未就绪，请等待页面加载完成或刷新页面后重试"))

        val reqId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<ComicScanResult>()
        pendingScans[reqId] = deferred

        return try {
            port.postMessage(
                JSONObject().apply {
                    put("cmd", "scan_comic")
                    put("requestId", reqId)
                    put("targetUrl", targetUrl)
                }
            )
            val result = withTimeout(timeoutMs) { deferred.await() }
            Result.success(result)
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            pendingScans.remove(reqId)
        }
    }

    fun startCanvasCapture(
        targetUrl: String,
        captureId: String,
        quality: Double,
        selectedIndices: List<Int>,
        listener: CanvasCaptureListener,
        format: String = "jpeg"
    ): Result<Unit> {
        val port = runtimePort
            ?: return Result.failure(IllegalStateException("扩展通道未连接，请切回漫画页面后重试"))

        activeCaptures[captureId] = listener
        return runCatching {
            port.postMessage(
                JSONObject().apply {
                    put("cmd", "start_canvas_capture")
                    put("captureId", captureId)
                    put("targetUrl", targetUrl)
                    put("quality", quality)
                    put("format", format)
                    put("selectedIndices", JSONArray(selectedIndices))
                }
            )
        }.onFailure {
            activeCaptures.remove(captureId)
        }
    }

    fun cancelCanvasCapture(captureId: String) {
        activeCaptures.remove(captureId) ?: return
        val port = runtimePort ?: return
        runCatching {
            port.postMessage(
                JSONObject().apply {
                    put("cmd", "cancel_canvas_capture")
                    put("captureId", captureId)
                }
            )
        }
    }

    private fun handleIncomingMessage(port: WebExtension.Port, json: JSONObject) {
        when (json.optString("event")) {
            "scan_result" -> {
                val reqId = json.optString("requestId")
                val deferred = pendingScans.remove(reqId) ?: return
                runCatching { ComicScanResult.fromJson(json) }
                    .onSuccess { deferred.complete(it) }
                    .onFailure { deferred.completeExceptionally(it) }
            }

            "scan_error" -> {
                val reqId = json.optString("requestId")
                val deferred = pendingScans.remove(reqId) ?: return
                deferred.completeExceptionally(
                    IllegalStateException(json.optString("error", "页面扫描失败"))
                )
            }

            "canvas_page" -> {
                val captureId = json.optString("captureId")
                val listener = activeCaptures[captureId] ?: return
                val payload = CanvasPagePayload(
                    captureId = captureId,
                    pageIndex = json.optInt("pageIndex", 0),
                    totalPages = json.optInt("totalPages", 0),
                    mimeType = json.optString("mimeType", "image/jpeg"),
                    base64Data = if (json.isNull("base64Data")) null else json.optString("base64Data").takeIf { it.isNotEmpty() },
                    fallbackUrl = if (json.isNull("fallbackUrl")) null else json.optString("fallbackUrl").takeIf { it.isNotEmpty() }
                )
                scope.launch {
                    runCatching { listener.onPage(payload) }
                    runCatching {
                        port.postMessage(
                            JSONObject().apply {
                                put("cmd", "canvas_page_ack")
                                put("captureId", captureId)
                                put("pageIndex", payload.pageIndex)
                            }
                        )
                    }
                }
            }

            "canvas_done" -> {
                val captureId = json.optString("captureId")
                val listener = activeCaptures.remove(captureId) ?: return
                val captured = json.optInt("capturedCount", 0)
                val failed = json.optInt("failedCount", 0)
                scope.launch {
                    runCatching { listener.onDone(captured, failed) }
                }
            }

            "canvas_error" -> {
                val captureId = json.optString("captureId")
                val listener = activeCaptures.remove(captureId) ?: return
                val err = json.optString("error", "Canvas 捕获失败")
                scope.launch {
                    runCatching { listener.onError(err) }
                }
            }
        }
    }

    companion object {
        const val NATIVE_APP_COMIC = "comic"
        private const val TAG = "ComicBridge"
    }
}
