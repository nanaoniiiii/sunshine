package com.alkaidlab.sunshine.ui.components

import com.alkaidlab.sunshine.i18n.tr
import android.content.ClipData
import android.content.ClipboardManager
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.compose.ui.platform.LocalView
import com.alkaidlab.sunshine.engine.InputBroker
import com.alkaidlab.sunshine.service.SunshineRuntimeManager
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.compose.foundation.text.selection.SelectionContainer
import com.alkaidlab.sunshine.usb.UsbPeerSession
import com.alkaidlab.sunshine.usb.UsbPeerManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** User-visible session; reads or writes the device clipboard only on explicit taps. */
@Composable
internal fun UsbPeerControls() {
    val context = LocalContext.current
    val peer by UsbPeerManager.session.collectAsState()
    val pending by UsbPeerManager.pending.collectAsState()
    var status by remember { mutableStateOf("") }
    var outboundText by remember(peer) { mutableStateOf("") }
    val session = peer
    val owner = LocalLifecycleOwner.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val runtime = remember { SunshineRuntimeManager.getInstance() }
    val display by runtime.virtualScreenState.collectAsState()
    LaunchedEffect(session) {
        while (session?.isOpen() == true) {
            if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                UsbPeerManager.collectPending()
            delay(200)
        }
    }
    if (session == null) {
        Text(tr("本机 USB 会话尚未就绪", "The local USB session is not ready"))
    } else {
        Text(tr("本机 USB 连接已启用（无需令牌）", "Local USB connection enabled (no token required)"))
        Text(tr("关闭 USB 管理即停止连接。", "Turn off USB management to disconnect."))
        Text(tr("文本与剪贴板内容仍需明确共享或接受，不会后台读取。", "Text and clipboard contents are never read in the background. You must explicitly share or accept them."))
        OutlinedTextField(value = outboundText, onValueChange = { outboundText = it.take(UsbPeerSession.LIMIT) })
        Button(onClick = {
            val offered = session.offerText(outboundText)
            status = if (offered) tr("文本已准备好，对端可读取一次", "Text ready. The peer can read it once.") else tr("文本为空或过长", "Text is empty or too long.")
            if (offered) outboundText = ""
        }) { Text(tr("共享一次输入的文本", "Share entered text once")) }
        Button(onClick = {
            val manager = context.getSystemService(ClipboardManager::class.java)
            val text = runCatching { manager.primaryClip?.getItemAt(0)?.text?.toString() }.getOrNull()
            status = if (text != null && session.offerClipboard(text)) tr("剪贴板已准备好，对端可读取一次", "Clipboard ready. The peer can read it once.") else tr("无纯文本，或超过 64 KiB", "No plain text found, or it exceeds 64 KiB.")
        }) { Text(tr("共享一次当前剪贴板", "Share current clipboard once")) }
        pending?.let { transfer ->
            Text(if (transfer.kind == UsbPeerSession.Kind.TEXT) tr("收到文本", "Received text") else tr("收到剪贴板", "Received clipboard"))
            SelectionContainer { Text(transfer.text.take(2000)) }
            if (transfer.kind == UsbPeerSession.Kind.TEXT && display.active && !display.busy &&
                display.displayId > 0 && display.displayId != view.display?.displayId) {
                Button(onClick = {
                    val target = runtime.virtualScreenState.value
                    if (!target.active || target.busy || target.displayId != display.displayId ||
                        target.displayId == view.display?.displayId || !view.hasWindowFocus()) {
                        status = tr("第二屏已经断开，未发送", "Second screen disconnected. Nothing was sent.")
                    } else {
                        val text = transfer.text
                        val keyEvents = if (text.length <= 512 && text.all { it.code in 32..126 })
                            runCatching { KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray()) }.getOrNull()
                        else null
                        if (keyEvents != null) {
                            InputBroker.text(text)
                            status = tr("已发送到第二屏；请确认目标文本框获得焦点", "Sent to the second screen. Make sure the target text field has focus.")
                        } else {
                            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(
                                ClipData.newPlainText("Sunshine", text)
                            )
                            // Wait for the stock guest clipboard listener, then recheck the intended display.
                            scope.launch {
                                delay(180)
                                val current = runtime.virtualScreenState.value
                                if (current.active && !current.busy && current.displayId == target.displayId &&
                                    current.displayId != view.display?.displayId && view.hasWindowFocus() &&
                                    com.alkaidlab.sunshine.usb.UsbManagementConsent.isEnabled(context)) runtime.pasteAndroidClipboard()
                            }
                            status = tr("已写入剪贴板并向第二屏发送粘贴键；目标应用若不支持，请手动粘贴", "Copied to the clipboard and sent a paste shortcut to the second screen. Paste manually if the app does not support the shortcut.")
                        }
                        UsbPeerManager.discardPending()
                    }
                }) { Text(tr("输入到当前可控第二屏", "Type into the active second screen")) }
            }
            Button(onClick = {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(
                    ClipData.newPlainText("Sunshine", transfer.text)
                )
                UsbPeerManager.discardPending()
                status = tr("已复制，可到目标应用粘贴", "Copied. You can paste it in the target app.")
            }) { Text(tr("写入 Android 剪贴板", "Copy to Android clipboard")) }
            Button(onClick = { UsbPeerManager.discardPending() }) { Text(tr("丢弃", "Discard")) }
        }
    }
    if (status.isNotBlank()) Text(status)
}
