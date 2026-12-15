package com.alkaidlab.sunshine.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.hardware.usb.UsbManager
import com.alkaidlab.sunshine.service.UsbDapProbe
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.foundation.text.selection.SelectionContainer
import com.alkaidlab.sunshine.usb.UsbPeerSession
import kotlinx.coroutines.delay

/** User-visible session; reads or writes the device clipboard only on explicit taps. */
@Composable
internal fun UsbPeerControls() {
    val context = LocalContext.current
    var peer by remember { mutableStateOf<UsbPeerSession?>(null) }
    var pending by remember { mutableStateOf<UsbPeerSession.Transfer?>(null) }
    var status by remember { mutableStateOf("") }
    var allowDap by remember { mutableStateOf(false) }
    var dapAllowed by remember(peer) { mutableStateOf(false) }
    val session = peer
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, session) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && session != null) {
                session.close()
                pending = null
                peer = null
                status = ""
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            session?.close()
        }
    }
    LaunchedEffect(session) {
        if (session != null) while (true) {
            if (pending == null) pending = session.take()
            delay(200)
        }
    }
    if (session == null) {
        Button(onClick = {
            status = ""
            runCatching { UsbPeerSession() }.onSuccess { peer = it }.onFailure { status = "Cannot open local peer session" }
        }) { Text("DroidDeck: open local USB/ADB peer session") }
    } else {
        SelectionContainer { Text("Local port: " + session.port + " / Pairing token: " + session.token) }
        Button(onClick = { session.close(); pending = null; peer = null; status = "" }) { Text("Close session") }
        Button(onClick = {
            val manager = context.getSystemService(ClipboardManager::class.java)
            val text = runCatching { manager.primaryClip?.getItemAt(0)?.text?.toString() }.getOrNull()
            status = if (text != null && session.offerClipboard(text)) "Clipboard ready for one peer read" else "No available plain text (64 KiB max)"
        }) { Text("Offer current clipboard once") }
        Button(onClick = {
            if (dapAllowed) {
                session.allowDap(null)
                dapAllowed = false
            } else allowDap = true
        }) { Text(if (dapAllowed) "Stop DAPLink forwarding" else "Authorize DAPLink for this peer") }
        if (allowDap) AlertDialog(
            onDismissRequest = { allowDap = false },
            title = { Text("Authorize connected DAPLink?") },
            text = { Text("This pairing may send debug commands that change the attached target. Only approve a trusted peer. Nothing is flashed automatically.") },
            dismissButton = { Button(onClick = { allowDap = false }) { Text("Cancel") } },
            confirmButton = {
                Button(onClick = {
                    allowDap = false
                    val usb = context.getSystemService(UsbManager::class.java)
                    val device = usb?.let(UsbDapProbe::find)
                    if (usb == null || device == null || !usb.hasPermission(device)) {
                        status = "Connect and authorize the DAPLink using the firmware information button first"
                    } else {
                        session.allowDap { command -> UsbDapProbe.exchange(usb, device, command) }
                        dapAllowed = true
                    }
                }) { Text("Authorize this session") }
            }
        )
        pending?.let { transfer ->
            Text(if (transfer.kind == UsbPeerSession.Kind.TEXT) "Received text" else "Received clipboard")
            SelectionContainer { Text(transfer.text.take(2000)) }
            Button(onClick = {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(
                    ClipData.newPlainText("DroidDeck", transfer.text)
                )
                pending = null
                status = "Copied; paste in the desired Android app"
            }) { Text("Apply to Android clipboard") }
            Button(onClick = { pending = null }) { Text("Discard") }
        }
    }
    if (status.isNotBlank()) Text(status)
}
