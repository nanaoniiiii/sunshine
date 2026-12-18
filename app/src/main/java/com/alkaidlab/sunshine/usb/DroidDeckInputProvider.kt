package com.alkaidlab.sunshine.usb

import android.content.AttributionSource
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import android.util.Log
import java.lang.reflect.Method

/**
 * Same permission-checked external provider access as Android's content command,
 * without starting a shell/ART process per keystroke. A Shizuku service has no
 * regular ActivityThread application registration for ContentResolver to use.
 */
internal class DroidDeckInputProvider {
    private val authority = "com.droiddeck.launcher.agent"
    private val token = Binder()
    private val userId = 0
    private val callingPackage get() = if (Process.myUid() == 0) "root" else "com.android.shell"
    private var binding: Binding? = null
    private var reportedConnectionFailure = false

    private data class Binding(
        val manager: Any, val release: Method, val provider: Any, val call: Method,
        val attribution: Any?,
    )

    fun connect(): Boolean {
        if (binding != null) return true
        return runCatching {
            val manager = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)
                ?: return false
            val am = Class.forName("android.app.IActivityManager")
            val intType = Int::class.javaPrimitiveType!!
            val release = am.getMethod("removeContentProviderExternalAsUser", String::class.java, IBinder::class.java, intType)
            val holder = am.getMethod("getContentProviderExternal", String::class.java, intType, IBinder::class.java, String::class.java)
                .invoke(manager, authority, userId, token, "Sunshine-DroidDeck-Keys") ?: return false
            try {
                val provider = Class.forName("android.app.ContentProviderHolder").getField("provider").get(holder)
                    ?: error("DroidDeck provider unavailable")
                val type = Class.forName("android.content.IContentProvider")
                val call = if (Build.VERSION.SDK_INT >= 31) {
                    type.getMethod("call", AttributionSource::class.java, String::class.java,
                        String::class.java, String::class.java, Bundle::class.java)
                } else {
                    type.methods.single { it.name == "call" && it.parameterTypes.lastOrNull() == Bundle::class.java }
                }
                val source = if (Build.VERSION.SDK_INT >= 31) {
                    AttributionSource.Builder(Process.myUid()).setPackageName(callingPackage).build()
                } else null
                binding = Binding(manager, release, provider, call, source)
                reportedConnectionFailure = false
                true
            } catch (e: Exception) {
                runCatching { release.invoke(manager, authority, token, userId) }
                throw e
            }
        }.onFailure {
            if (!reportedConnectionFailure) {
                reportedConnectionFailure = true
                Log.w("SunshineUsbKeys", "Could not connect directly to DroidDeck input", it.cause ?: it)
            }
        }.getOrDefault(false)
    }

    fun input(request: String): String? {
        val b = binding ?: return null
        val extra = Bundle().apply { putString("request", request) }
        val reply = (if (b.attribution != null) {
            b.call.invoke(b.provider, b.attribution, authority, "input", null, extra)
        } else if (b.call.parameterCount == 6) {
            b.call.invoke(b.provider, callingPackage, null, authority, "input", null, extra)
        } else {
            b.call.invoke(b.provider, callingPackage, authority, "input", null, extra)
        }) as? Bundle
        return reply?.getString("json")
    }

    fun close() {
        val b = binding ?: return
        binding = null
        runCatching { b.release.invoke(b.manager, authority, token, userId) }
    }
}
