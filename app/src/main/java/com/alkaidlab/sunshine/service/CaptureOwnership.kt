package com.alkaidlab.sunshine.service

/** Reports the active projection when Android lets the shell inspect it. */
sealed class CaptureOwnership {
    object None : CaptureOwnership()
    object Unknown : CaptureOwnership()
    data class Active(val packageName: String) : CaptureOwnership()

    fun permitsCapture(packageName: String, initialStartup: Boolean, streamRequested: Boolean): Boolean = when (this) {
        None -> true
        Unknown -> initialStartup || streamRequested
        is Active -> this.packageName == packageName
    }
    companion object {
        fun parse(dump: String?): CaptureOwnership {
            if (dump == null) return Unknown
            val value = dump.substringAfter("Media Projection:", "").trim()
            if (value == "null") return None
            val match = Regex("^\\(([A-Za-z0-9_.]+), uid=\\d+\\): TYPE_[A-Z_]+(?:\\s|$)").find(value)
            return match?.groupValues?.get(1)?.let { Active(it) } ?: Unknown
        }
    }
}
