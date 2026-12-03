package com.lightreader.ui.settings

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.lightreader.AppContainer
import com.lightreader.R
import com.lightreader.core.sync.NearbyInvitation
import com.lightreader.core.sync.NearbyMode
import com.lightreader.core.sync.NearbyResult
import com.lightreader.core.sync.NearbySession
import com.lightreader.core.sync.NearbyTransport
import com.lightreader.core.sync.PairedDevice
import com.lightreader.core.sync.SyncPhase
import com.lightreader.core.sync.SyncWork
import com.lightreader.core.util.AppStrings
import javax.crypto.AEADBadTagException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

private sealed interface NearbyStatus {
    data object Idle : NearbyStatus
    data class Working(val work: SyncWork) : NearbyStatus
    data class Waiting(val invitation: NearbyInvitation) : NearbyStatus
    data object Connecting : NearbyStatus
    data class Done(val result: NearbyResult) : NearbyStatus
    data class Failed(val details: String) : NearbyStatus
}

private class NearbyViewModel(private val container: AppContainer) : ViewModel() {
    val transport = NearbyTransport(container.applicationContext)
    val status = MutableStateFlow<NearbyStatus>(NearbyStatus.Idle)
    val devices = MutableStateFlow<List<PairedDevice>>(emptyList())
    @Volatile private var session: NearbySession? = null
    private var running: Job? = null

    fun refreshDevices() {
        viewModelScope.launch {
            try {
                devices.value = kotlinx.coroutines.withContext(Dispatchers.IO) { transport.pairedDevices() }
                if (running?.isActive != true) {
                    if (devices.value.isEmpty()) fail(AppStrings.get(R.string.sync_no_devices))
                    else status.value = NearbyStatus.Idle
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                devices.value = emptyList()
                if (running?.isActive != true) fail(error.message.orEmpty())
            }
        }
    }

    fun start(mode: NearbyMode, host: Boolean, address: String = "", code: String = "") {
        if (running?.isActive == true) return
        val active = NearbySession()
        session = active
        status.value = NearbyStatus.Working(SyncWork(SyncPhase.PREPARE))
        running = viewModelScope.launch {
            var timedOut = false
            val limit = launch {
                delay(30 * 60 * 1000L)
                timedOut = true
                active.close()
            }
            try {
                fun publish(value: NearbyStatus) {
                    if (session === active) status.value = value
                }
                val result = container.nearbyLibrarySync.run(host, { publish(NearbyStatus.Working(it)) }) {
                    publish(NearbyStatus.Connecting)
                    if (host) transport.host(mode, active) { publish(NearbyStatus.Waiting(it)) }
                    else transport.join(mode, address, code, active)
                }
                if (session === active) status.value = NearbyStatus.Done(result)
            } catch (cancelled: CancellationException) {
                if (timedOut && session === active) fail(AppStrings.get(R.string.sync_timeout))
                else throw cancelled
            } catch (error: Exception) {
                if (session === active) {
                    fail(when {
                        timedOut || error is java.net.SocketTimeoutException -> AppStrings.get(R.string.sync_timeout)
                        error is AEADBadTagException -> AppStrings.get(R.string.sync_code_error)
                        else -> error.message.orEmpty()
                    })
                }
            } finally {
                limit.cancel()
                active.close()
                if (session === active) session = null
            }
        }
    }

    fun fail(details: String) {
        status.value = NearbyStatus.Failed(details)
    }

    fun stop() {
        val cancelled = session
        session = null
        running?.cancel()
        cancelled?.close()
        status.value = NearbyStatus.Idle
    }

    override fun onCleared() {
        session?.close()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NearbySyncScreen(container: AppContainer, onBack: () -> Unit) {
    val model: NearbyViewModel = viewModel(factory = viewModelFactory { initializer { NearbyViewModel(container) } })
    val status by model.status.collectAsStateWithLifecycle()
    val devices by model.devices.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var mode by rememberSaveable { mutableStateOf(NearbyMode.LAN.name) }
    val selected = NearbyMode.valueOf(mode)
    var address by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var deviceId by rememberSaveable { mutableStateOf("") }
    var permissionAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) permissionAction?.invoke()
        else model.fail(AppStrings.get(R.string.sync_need_permission))
        permissionAction = null
    }
    fun bluetooth(action: () -> Unit) {
        if (model.transport.hasBluetoothPermission()) action()
        else {
            permissionAction = action
            askPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }
    }
    val busy = status is NearbyStatus.Working || status is NearbyStatus.Waiting || status == NearbyStatus.Connecting
    val view = LocalView.current
    DisposableEffect(view, busy) {
        val previous = view.keepScreenOn
        if (busy) view.keepScreenOn = true
        onDispose { if (busy) view.keepScreenOn = previous }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(AppStrings.get(R.string.nearby_sync_title)) },
                navigationIcon = {
                    TextButton(onClick = { model.stop(); onBack() }) {
                        Text(AppStrings.get(R.string.sync_back))
                    }
                },
            )
        },
    ) { insets ->
        Column(
            modifier = Modifier.padding(insets).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(AppStrings.get(R.string.sync_intro), style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilterChip(selected = selected == NearbyMode.LAN, enabled = !busy,
                    onClick = { mode = NearbyMode.LAN.name },
                    label = { Text(AppStrings.get(R.string.sync_lan)) })
                FilterChip(selected = selected == NearbyMode.BLUETOOTH, enabled = !busy,
                    onClick = { mode = NearbyMode.BLUETOOTH.name },
                    label = { Text(AppStrings.get(R.string.sync_bluetooth)) })
            }
            Text(AppStrings.get(if (selected == NearbyMode.LAN) R.string.sync_lan_hint else R.string.sync_bt_hint),
                style = MaterialTheme.typography.bodySmall)
            if (busy) {
                SyncOperation(status) { value ->
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("LightReader", value))
                }
                OutlinedButton(onClick = model::stop) { Text(AppStrings.get(R.string.sync_stop)) }
            } else {
                SyncOperation(status) {}
                Button(
                    onClick = {
                        if (selected == NearbyMode.BLUETOOTH) bluetooth { model.start(selected, true) }
                        else model.start(selected, true)
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(AppStrings.get(R.string.sync_wait_button)) }
                HorizontalDivider()
                Text(AppStrings.get(R.string.sync_connect_button), style = MaterialTheme.typography.titleMedium)
                if (selected == NearbyMode.LAN) {
                    OutlinedTextField(
                        value = address, onValueChange = { address = it.take(35) },
                        label = { Text(AppStrings.get(R.string.sync_address)) },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = { bluetooth(model::refreshDevices) }) {
                            Text(AppStrings.get(R.string.sync_load_devices))
                        }
                        TextButton(onClick = {
                            runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                                .onFailure { model.fail(AppStrings.get(R.string.sync_no_devices)) }
                        }) { Text(AppStrings.get(R.string.sync_bt_settings)) }
                    }
                    for (device in devices) {
                        FilterChip(selected = device.address == deviceId, onClick = { deviceId = device.address },
                            label = { Text("${device.name} · ${device.address.takeLast(5)}") })
                    }
                }
                OutlinedTextField(
                    value = code, onValueChange = { code = it.take(28) },
                    label = { Text(AppStrings.get(R.string.sync_code)) },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                )
                OutlinedButton(
                    onClick = {
                        if (selected == NearbyMode.LAN) model.start(selected, false, address, code)
                        else bluetooth { model.start(selected, false, deviceId, code) }
                    },
                    enabled = code.isNotBlank() && (if (selected == NearbyMode.LAN) address else deviceId).isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(AppStrings.get(R.string.sync_connect_button)) }
            }
        }
    }
}

@Composable
private fun SyncOperation(status: NearbyStatus, copy: (String) -> Unit) {
    when (status) {
        NearbyStatus.Idle -> Unit
        NearbyStatus.Connecting -> {
            Text(AppStrings.get(R.string.sync_connecting))
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        is NearbyStatus.Waiting -> {
            Text(AppStrings.get(R.string.sync_waiting))
            for (endpoint in status.invitation.addresses) {
                SelectionContainer { Text(endpoint, style = MaterialTheme.typography.titleLarge) }
            }
            SelectionContainer {
                Text(status.invitation.code.chunked(4).joinToString("-"), style = MaterialTheme.typography.headlineSmall)
            }
            TextButton(onClick = { copy(status.invitation.code) }) {
                Text(AppStrings.get(R.string.sync_copy_code))
            }
        }
        is NearbyStatus.Working -> {
            val work = status.work
            val phase = when (work.phase) {
                SyncPhase.PREPARE -> R.string.sync_preparing
                SyncPhase.SEND -> R.string.sync_sending
                SyncPhase.RECEIVE -> R.string.sync_receiving
                SyncPhase.SAVE -> R.string.sync_saving
            }
            Text(AppStrings.get(phase))
            if (work.total > 0) {
                Text("${work.count + 1}/${work.total}  ${work.name}", style = MaterialTheme.typography.bodySmall)
                LinearProgressIndicator(progress = { work.count.toFloat() / work.total }, modifier = Modifier.fillMaxWidth())
            } else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        is NearbyStatus.Failed -> {
            val line = status.details.ifBlank { AppStrings.get(R.string.sync_connection_closed) }
            Text(AppStrings.get(R.string.sync_failed, line), color = MaterialTheme.colorScheme.error)
        }
        is NearbyStatus.Done -> {
            val r = status.result
            Text(AppStrings.get(R.string.sync_done, r.sent, r.received, r.progress, r.bookmarks))
            if (r.skipped > 0) Text(AppStrings.get(R.string.sync_skipped, r.skipped))
        }
    }
}
