package com.alkaidlab.sunshine.service

import com.alkaidlab.sunshine.i18n.tr
/** Only a user-selected session changes the device display; joining sessions do not. */
object FullscreenDisplay {
    data class Size(val width: Int, val height: Int) {
        override fun toString() = "${width}x$height"
    }
    enum class FixedRotationPolicy(val token: String) {
        DEFAULT("default"),
        DISABLED("disabled"),
        ENABLED("enabled"),
        IF_NO_AUTO_ROTATION("enabled_if_no_auto_rotation")
    }
    data class RotationSetting(val autoRotate: Boolean, val lockedRotation: Int?)
    data class Snapshot(val override: Size?, val rotation: Int,
        val physical: Size = Size(1440, 3168), val autoRotate: Boolean = false, val userRotation: Int = rotation,
        val fixedRotation: Boolean = false, val fixedRotationPolicy: FixedRotationPolicy? = null)
    data class Result(val applied: Boolean, val message: String)
    interface Backend {
        fun snapshot(): Snapshot?
        fun rotation(): Int
        fun setRotation(rotation: Int, autoRotate: Boolean = false): Boolean
        fun setFixedRotation(enabled: Boolean): Boolean
        fun setFixedRotationPolicy(policy: FixedRotationPolicy): Boolean = when (policy) {
            FixedRotationPolicy.ENABLED -> setFixedRotation(true)
            FixedRotationPolicy.DISABLED -> setFixedRotation(false)
            else -> false
        }
        /** Record a recovery snapshot after validation and before the first system mutation. */
        fun prepareMutation(before: Snapshot): Boolean = true
        fun setOverride(size: Size?): Boolean
        fun awaitDisplay(size: Size): Boolean
        fun syncCapture(): Boolean
    }
    fun baseSize(request: Size, rotation: Int): Size =
        if (rotation % 2 == 1) Size(request.height, request.width) else request
    fun targetRotation(request: Size, physical: Size, current: Int): Int {
        val targetOdd = (request.width > request.height) != (physical.width > physical.height)
        return if ((current % 2 == 1) == targetOdd) current else if (targetOdd) 1 else 0
    }

    /** Android renamed these wm subcommands; match whole help tokens, not suffixes. */
    fun rotationCommand(help: String, fixed: Boolean = false): String? {
        val names = if (fixed) listOf("fixed-to-user-rotation", "set-fix-to-user-rotation")
            else listOf("user-rotation", "set-user-rotation")
        return names.firstOrNull { Regex("(?m)^\\s*${Regex.escape(it)}(?:\\s|$)").containsMatchIn(help) }
    }

    fun parseOverride(output: String): Snapshot? {
        val sizePattern = Regex("""(\d+)\s*[xX×]\s*(\d+)""")
        fun sizeField(label: String): List<String> =
            Regex("""(?im)^[ \t]*$label[ \t]*:[ \t]*([^\r\n]*)""")
                .findAll(output).map { it.groupValues[1].trim() }.toList()
        fun parseSize(value: String): Size? {
            val match = sizePattern.matchEntire(value) ?: return null
            val width = match.groupValues[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
            val height = match.groupValues[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
            return Size(width, height)
        }
        val physical = sizeField("Physical size").singleOrNull()?.let(::parseSize) ?: return null
        val overrides = sizeField("Override size")
        // A malformed existing override is not equivalent to having no override.
        val override = if (overrides.isEmpty()) null
            else overrides.singleOrNull()?.let(::parseSize) ?: return null
        return Snapshot(override, 0, physical)
    }

    fun parseFixedRotationPolicy(output: String): FixedRotationPolicy? =
        FixedRotationPolicy.entries.firstOrNull { it.token == output.trim() }

    fun parseRotationSetting(output: String): RotationSetting? {
        val value = output.trim()
        if (value == "free") return RotationSetting(true, null)
        val angle = Regex("""lock[ \t]+([0-3])""").matchEntire(value)
            ?.groupValues?.get(1)?.toInt() ?: return null
        return RotationSetting(false, angle)
    }

    fun parseFixedRotation(output: String): Boolean? {
        val display = Regex("(?m)^\\s*Display: mDisplayId=0\\b[\\s\\S]*?(?=\\n\\s*Display: mDisplayId=|\\z)")
            .find(output)?.value ?: return null
        return when (Regex("mFixedToUserRotation=(true|false)\\b").find(display)?.groupValues?.get(1)) {
            "true" -> true
            "false" -> false
            else -> null
        }
    }
    fun restore(before: Snapshot, backend: Backend): Boolean {
        // Restoration is best effort across independent system settings. One
        // rejected write must not strand rotation or leave capture on old pixels.
        fun attempt(write: () -> Boolean): Boolean = try { write() } catch (_: Exception) { false }
        val size = attempt { backend.setOverride(before.override) }
        val fixed = attempt {
            before.fixedRotationPolicy?.let(backend::setFixedRotationPolicy)
                ?: backend.setFixedRotation(before.fixedRotation)
        }
        val rotation = attempt { backend.setRotation(before.userRotation, before.autoRotate) }
        val capture = attempt { backend.syncCapture() }
        return size && fixed && rotation && capture
    }

    /** Roll back even a shell failure: an OEM may change the display before reporting failure. */
    fun apply(request: Size, backend: Backend, isCurrent: () -> Boolean): Result {
        if (request.width !in 1..8192 || request.height !in 1..8192)
            return Result(false, tr("该连接的分辨率无法用于本机显示", "This stream resolution is not supported by the host display"))
        if (!isCurrent()) return Result(false, tr("该连接已结束，请重新选择", "This connection ended. Select an active connection."))
        val before = try { backend.snapshot() } catch (_: Exception) { null }
            ?: return Result(false, tr("无法读取本机分辨率，未进行修改", "Could not read the host resolution. No changes were made."))
        if (!isCurrent()) return Result(false, tr("连接已结束，未进行修改", "The connection ended. No changes were made."))
        val prepared = try { backend.prepareMutation(before) } catch (_: Exception) { false }
        if (!prepared) return Result(false, tr("无法保存原始显示设置，未进行修改", "Could not save the original display settings. No changes were made."))
        try {
            if (!isCurrent()) return Result(false, tr("该连接已结束，请重新选择", "This connection ended. Select an active connection."))
            val rotation = targetRotation(request, before.physical, before.rotation)
            // A rotation lock alone is ignored by portrait-only activities and launchers.
            check(backend.setFixedRotation(true))
            check(backend.setRotation(rotation))
            check(backend.setOverride(baseSize(request, rotation)))
            if (!backend.awaitDisplay(request)) {
                // An OEM can rotate the display when its natural dimensions change.
                check(isCurrent())
                check(backend.setOverride(baseSize(request, backend.rotation())))
                check(backend.awaitDisplay(request))
            }
            check(isCurrent())
            check(backend.syncCapture())
            check(isCurrent())
            return Result(true, tr("已按 ${request.width} × ${request.height} 全屏显示", "Fullscreen set to ${request.width} × ${request.height}"))
        } catch (_: Exception) {
            val restored = restore(before, backend)
            return Result(false, if (restored) tr("全屏切换未完成，已恢复原分辨率；现有连接保持", "Fullscreen switch failed. The original resolution was restored and the connection remains active.")
                else tr("全屏切换未完成，恢复原分辨率失败，请检查 Shizuku 和系统显示设置", "Fullscreen switch failed and the original resolution could not be restored. Check Shizuku and Android display settings."))
        }
    }
}
