package com.alkaidlab.sunshine.service

import com.alkaidlab.sunshine.i18n.tr
/** The platform explicitly refused the operation rather than throwing mid-transition. */
internal class PanelPowerRequestRejected : IllegalStateException(tr("系统未接受主屏电源请求", "Android did not accept the main-screen power request"))

/** State changes are serialized by VirtualDisplayUserService. */
internal class MainPanelPower(private val resolve: () -> (Boolean) -> Unit) {
    private var restoreAction: ((Boolean) -> Unit)? = null
    var isBlanked: Boolean = false
        private set

    /** Resolve capability before callers detach displays or change input routing. */
    fun prepare(): (Boolean) -> Unit = restoreAction ?: resolve()

    fun blank(action: (Boolean) -> Unit = prepare()) {
        val previous = restoreAction
        restoreAction = action
        try {
            action(false)
            isBlanked = true
        } catch (error: PanelPowerRequestRejected) {
            // Explicit rejection is not a partial off transition. Keep any prior
            // successful blanking, but do not invent a fresh restoration obligation.
            restoreAction = previous
            throw error
        } catch (error: Exception) {
            // A failing platform call is not proof that no power state changed.
            try { restore() } catch (cleanup: Exception) { error.addSuppressed(cleanup) }
            throw error
        }
    }

    fun reapplyBlank() {
        if (isBlanked) restoreAction?.invoke(false)
    }

    fun restore() {
        val action = restoreAction ?: return
        action(true)
        restoreAction = null
        isBlanked = false
    }

    companion object {
        fun physicalId(ids: LongArray, defaultAddress: Long?, defaultUniqueId: String?): Long? {
            val localId = defaultUniqueId?.takeIf { it.startsWith("local:") }
                ?.substringAfter("local:")?.toLongOrNull()
            return listOfNotNull(defaultAddress, localId).firstOrNull { it in ids } ?: ids.singleOrNull()
        }
    }
}

internal data class MainPanelPowerSnapshot(
    val identity: String,
    val isOn: Boolean,
    val isCommittedOn: Boolean,
)

internal fun verifyPanelPowerRequest(
    on: Boolean,
    accepted: Boolean,
    originalPanel: String?,
    readCurrentPanel: () -> MainPanelPowerSnapshot?,
) {
    if (accepted) return
    if (on && originalPanel != null) {
        val panel = readCurrentPanel()
        if (panel?.identity == originalPanel && panel.isOn && panel.isCommittedOn) return
    }
    throw PanelPowerRequestRejected()
}
