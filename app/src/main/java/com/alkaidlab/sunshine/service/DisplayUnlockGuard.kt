package com.alkaidlab.sunshine.service

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.IBinder
import android.os.Process

/** Require authentication only when Android says this user's apps are locked. */
internal fun requireDisplayUserUnlocked(context: Context, message: String) {
    // isKeyguardLocked also stays true for trusted/swipe-dismissible keyguards.
    val locked = try {
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        keyguard.isDeviceLocked
    } catch (error: IllegalStateException) {
        if (!useDirectDisplayLockQuery(Build.VERSION.SDK_INT, Process.myUid(), error.message)) throw error
        try {
            queryDisplayUserLock(context)
        } catch (fallback: Exception) {
            // Never assume unlocked if the system cannot answer the lock query.
            throw IllegalStateException(message, fallback)
        }
    }
    check(!locked) { message }
}

internal fun useDirectDisplayLockQuery(sdk: Int, uid: Int, error: String?): Boolean =
    sdk >= 36 && (uid == 0 || uid == 2000) && error == "ApplicationSharedMemory not initialized"

private fun queryDisplayUserLock(context: Context): Boolean {
    // A shell UserService started by app_process may lack ApplicationSharedMemory,
    // which KeyguardManager's constructor needs for WindowManagerGlobal. Ask the
    // same TrustManager service with the identical Context user and device IDs.
    val binder = Class.forName("android.os.ServiceManager")
        .getMethod("getService", String::class.java).invoke(null, "trust") as? IBinder
        ?: error("TrustManager service is unavailable")
    val stub = Class.forName("android.app.trust.ITrustManager\$Stub")
    val trust = stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        ?: error("TrustManager interface is unavailable")
    val userId = Context::class.java.getMethod("getUserId").invoke(context) as Int
    val deviceId = Context::class.java.getMethod("getDeviceId").invoke(context) as Int
    val integer = Int::class.javaPrimitiveType
    return Class.forName("android.app.trust.ITrustManager").getMethod("isDeviceLocked", integer, integer)
        .invoke(trust, userId, deviceId) as Boolean
}
