package com.alkaidlab.sunshine.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.compose.ui.platform.LocalView
import com.alkaidlab.sunshine.engine.InputBroker
import com.alkaidlab.sunshine.service.SunshineRuntimeManager
import androidx.compose.material3.AlertDialog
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
    var allowDap by remember { mutableStateOf(false) }
    val dapAllowed by UsbPeerManager.dapAllowed.collectAsState()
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
        Button(onClick = {
            status = ""
            if (!UsbPeerManager.open(context)) status = "无法开启本机对端会话"
        }) { Text("开启本机／USB ADB 会话") }
    } else {
        SelectionContainer { Text("本机端口：" + session.port + " ／配对令牌：" + session.token) }
        Text("长期授权：离开页面或切到后台仍可用，关闭会话／USB 管理时停止")
        Text("DAPLink 拔出或撤销系统 USB 权限时停止转发；文本和剪贴板仍需明确确认")
        OutlinedTextField(value = outboundText, onValueChange = { outboundText = it.take(UsbPeerSession.LIMIT) })
        Button(onClick = {
            status = if (session.offerText(outboundText)) "文本已准备好，对端可读取一次" else "文本为空或过长"
            if (status == "文本已准备好，对端可读取一次") outboundText = ""
        }) { Text("共享一次输入的文本") }
        Button(onClick = { UsbPeerManager.close(); status = "" }) { Text("关闭会话") }
        Button(onClick = {
            val manager = context.getSystemService(ClipboardManager::class.java)
            val text = runCatching { manager.primaryClip?.getItemAt(0)?.text?.toString() }.getOrNull()
            status = if (text != null && session.offerClipboard(text)) "剪贴板已准备好，对端可读取一次" else "无纯文本，或超过 64 KiB"
        }) { Text("共享一次当前剪贴板") }
        Button(onClick = {
            if (dapAllowed) {
                UsbPeerManager.revokeDap()
            } else allowDap = true
        }) { Text(if (dapAllowed) "停止转发 DAPLink" else "授权当前对端使用 DAPLink") }
        if (allowDap) AlertDialog(
            onDismissRequest = { allowDap = false },
            title = { Text("授权已连接的 DAPLink？") },
            text = { Text("对端可发送可能修改目标设备的调试命令。请仅授权可信对端，不会自动烧录。") },
            dismissButton = { Button(onClick = { allowDap = false }) { Text("取消") } },
            confirmButton = {
                Button(onClick = {
                    allowDap = false
                    if (!UsbPeerManager.authorizeDap()) {
                        status = "请连接 DAPLink，并先通过读取固件版本授权"
                    } else status = "DAPLink 已长期授权，拔出设备或主动停止时撤销"
                }) { Text("长期授权当前对端") }
            }
        )
        pending?.let { transfer ->
            Text(if (transfer.kind == UsbPeerSession.Kind.TEXT) "收到文本" else "收到剪贴板")
            SelectionContainer { Text(transfer.text.take(2000)) }
            if (transfer.kind == UsbPeerSession.Kind.TEXT && display.active && !display.busy &&
                display.displayId > 0 && display.displayId != view.display?.displayId) {
                Button(onClick = {
                    val target = runtime.virtualScreenState.value
                    if (!target.active || target.busy || target.displayId != display.displayId ||
                        target.displayId == view.display?.displayId || !view.hasWindowFocus()) {
                        status = "第二屏已经断开，未发送"
                    } else {
                        val text = transfer.text
                        val keyEvents = if (text.length <= 512 && text.all { it.code in 32..126 })
                            runCatching { KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray()) }.getOrNull()
                        else null
                        if (keyEvents != null) {
                            InputBroker.text(text)
                            status = "已发送到第二屏；请确认目标文本框获得焦点"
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
                                    context.getSharedPreferences("usb_management", android.content.Context.MODE_PRIVATE)
                                        .getBoolean("enabled", false)) runtime.pasteAndroidClipboard()
                            }
                            status = "已写入剪贴板并向第二屏发送粘贴键；目标应用若不支持，请手动粘贴"
                        }
                        UsbPeerManager.discardPending()
                    }
                }) { Text("输入到当前可控第二屏") }
            }
            Button(onClick = {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(
                    ClipData.newPlainText("Sunshine", transfer.text)
                )
                UsbPeerManager.discardPending()
                status = "已复制，可到目标应用粘贴"
            }) { Text("写入 Android 剪贴板") }
            Button(onClick = { UsbPeerManager.discardPending() }) { Text("丢弃") }
        }
    }
    if (status.isNotBlank()) Text(status)
}
