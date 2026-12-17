package com.alkaidlab.sunshine.ui.screens

import com.alkaidlab.sunshine.i18n.tr
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.alkaidlab.sunshine.data.ClientItem
import com.alkaidlab.sunshine.ui.components.*
import com.alkaidlab.sunshine.ui.theme.*
import com.alkaidlab.sunshine.ui.viewmodel.SunshineViewModel

@Composable
fun PairingScreen(viewModel: SunshineViewModel) {
    val clients by viewModel.clients.collectAsState()
    var pin by rememberSaveable { mutableStateOf("") }
    var rename by remember { mutableStateOf<ClientItem?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var unpair by remember { mutableStateOf<ClientItem?>(null) }
    var unpairAll by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    fun submit() { if (pin.length == 4) { viewModel.submitPin(pin); pin = "" } }
    LaunchedEffect(Unit) { viewModel.fetchClients() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PagePadding,
        verticalArrangement = Arrangement.spacedBy(20.dp)) {
        item { PageHeader(tr("设备", "Devices"), tr("已配对 ${clients.size} 台设备", "${clients.size} paired devices")) {
            IconButton(onClick = { viewModel.fetchAll() }) { Icon(Icons.Default.Refresh, tr("刷新设备", "Refresh devices")) }
        } }
        item { SectionCard(tr("配对新设备", "Pair a new device"), Icons.Default.AddLink) {
            Text(tr("在 Moonlight 中点击这台设备，将客户端显示的 4 位数字填入下方。", "Select this host in Moonlight, then enter the four-digit PIN shown on the client."),
                color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
            PinField(pin, { pin = it }, Modifier.fillMaxWidth(), ::submit)
            PrimaryButton(onClick = ::submit, enabled = pin.length == 4, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(tr("确认配对", "Confirm pairing"))
            }
        } }
        item { Text(tr("已配对设备", "Paired devices"), style = MaterialTheme.typography.titleMedium) }
        if (clients.isEmpty()) item { SectionCard {
            EmptyState(Icons.Default.Devices, tr("还没有已配对的设备", "No paired devices yet"), tr("在 Moonlight 添加首页的连接地址即可开始配对。", "Add the connection address from Home in Moonlight to start pairing."))
        } }
        items(clients, key = { it.uuid }) { client ->
            var details by rememberSaveable(client.uuid) { mutableStateOf(false) }
            SectionCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Default.Devices, null, tint = PrimaryCyan, modifier = Modifier.size(24.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(client.name, style = MaterialTheme.typography.titleMedium)
                        Text(tr("设备标识 · ${client.uuid.take(8)}", "Device ID · ${client.uuid.take(8)}"), style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                    }
                    if (client.active) StatusTag(tr("推流中", "Streaming"), AccentGreen)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { rename = client; name = client.name }) {
                        Icon(Icons.Default.Edit, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(tr("改名", "Rename"))
                    }
                    TextButton(onClick = { details = !details }) { Text(if (details) tr("收起", "Hide") else tr("详情", "Details")) }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = { unpair = client }) { Icon(Icons.Default.LinkOff, tr("解除 ${client.name} 的配对", "Unpair ${client.name}"), tint = AccentRed) }
                }
                if (details) {
                    Text(client.uuid, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                    TextButton(onClick = { clipboard.setText(AnnotatedString(client.uuid)) }) { Text(tr("复制设备标识", "Copy device ID")) }
                }
            }
        }
        if (clients.isNotEmpty()) item {
            TextButton(onClick = { unpairAll = true }, colors = ButtonDefaults.textButtonColors(contentColor = AccentRed)) {
                Text(tr("解除所有设备配对", "Unpair all devices"))
            }
        }
    }
    rename?.let { target ->
        AlertDialog(onDismissRequest = { rename = null }, title = { Text(tr("设备名称", "Device name")) },
            text = { OutlinedTextField(name, { name = it }, label = { Text(tr("名称", "Name")) }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { viewModel.renameClient(target.uuid, name.trim()); rename = null }) { Text(tr("保存", "Save")) } },
            dismissButton = { TextButton(onClick = { rename = null }) { Text(tr("取消", "Cancel")) } })
    }
    if (unpair != null || unpairAll) AlertDialog(onDismissRequest = { unpair = null; unpairAll = false },
        title = { Text(if (unpairAll) tr("解除所有设备配对？", "Unpair all devices?") else tr("解除 ${unpair?.name} 的配对？", "Unpair ${unpair?.name}?")) },
        text = { Text(tr("解除后需要重新输入配对码才能再次连接。", "You'll need to enter a new pairing PIN to reconnect.")) },
        confirmButton = { TextButton(onClick = {
            if (unpairAll) viewModel.unpairAll() else unpair?.let { viewModel.unpairClient(it.uuid) }
            unpair = null; unpairAll = false
        }) { Text(tr("解除配对", "Unpair"), color = AccentRed) } },
        dismissButton = { TextButton(onClick = { unpair = null; unpairAll = false }) { Text(tr("取消", "Cancel")) } })
}
