package com.nodownload.app.browser

import android.content.Context
import android.util.Log
import com.nodownload.app.comic.ComicBridge
import com.nodownload.app.sniffer.SnifferBridge
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.WebExtension

object GeckoRuntimeHolder {
    private const val TAG = "GeckoRuntimeHolder"
    const val CHROME_MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    @Volatile
    private var runtime: GeckoRuntime? = null

    @Volatile
    private var extensionInstalled = false

    @Volatile
    var builtInExtension: WebExtension? = null
        private set

    fun getOrCreate(
        context: Context,
        bridge: SnifferBridge,
        comicBridge: ComicBridge? = null
    ): GeckoRuntime {
        val existing = runtime
        if (existing != null) {
            ensureSnifferInstalled(existing, bridge, comicBridge)
            return existing
        }
        return synchronized(this) {
            val contentBlocking = ContentBlocking.Settings.Builder()
                .antiTracking(ContentBlocking.AntiTracking.NONE)
                .enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.NONE)
                .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_ALL)
                .cookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
                .build()

            runtime ?: GeckoRuntime.create(
                context.applicationContext,
                GeckoRuntimeSettings.Builder()
                    .javaScriptEnabled(true)
                    .webFontsEnabled(true)
                    .preferredColorScheme(GeckoRuntimeSettings.COLOR_SCHEME_SYSTEM)
                    .contentBlocking(contentBlocking)
                    .consoleOutput(false)
                    .build()
            ).also { rt ->
                runtime = rt
                ensureSnifferInstalled(rt, bridge, comicBridge)
            }
        }
    }

    private fun ensureSnifferInstalled(
        rt: GeckoRuntime,
        bridge: SnifferBridge,
        comicBridge: ComicBridge?
    ) {
        if (extensionInstalled) {
            builtInExtension?.let { ext ->
                comicBridge?.let { cb ->
                    ext.setMessageDelegate(cb.createRuntimeDelegate(), ComicBridge.NATIVE_APP_COMIC)
                }
            }
            return
        }
        extensionInstalled = true
        rt.webExtensionController
            .installBuiltIn("resource://android/assets/sniffer/")
            .accept(
                { ext ->
                    if (ext != null) {
                        ext.setMessageDelegate(bridge, "sniffer")
                        comicBridge?.let { cb ->
                            ext.setMessageDelegate(cb.createRuntimeDelegate(), ComicBridge.NATIVE_APP_COMIC)
                        }
                        builtInExtension = ext
                        Log.i(TAG, "Built-in sniffer WebExtension installed: ${ext.id}")
                    }
                },
                { err ->
                    extensionInstalled = false
                    Log.e(TAG, "Failed to install sniffer WebExtension", err)
                }
            )
    }
}
