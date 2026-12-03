package com.lightreader.core.sync

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.Closeable
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException

internal enum class NearbyMode { LAN, BLUETOOTH }

internal data class PairedDevice(val address: String, val name: String)

internal data class NearbyInvitation(val code: String, val addresses: List<String> = emptyList())

/** Owns the currently blocking accept, connect or transfer call, so Stop can unblock it. */
internal class NearbySession : Closeable {
    private var connection: Closeable? = null
    private var closed = false

    @Synchronized
    fun <T : Closeable> track(next: T): T {
        if (closed) {
            runCatching { next.close() }
            throw CancellationException()
        }
        runCatching { connection?.close() }
        connection = next
        return next
    }

    @Synchronized
    override fun close() {
        closed = true
        runCatching { connection?.close() }
        connection = null
    }
}

@SuppressLint("MissingPermission") // adapter() checks the runtime permission before every operation.
internal class NearbyTransport(private val context: Context) {
    fun hasBluetoothPermission(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun pairedDevices(): List<PairedDevice> = adapter().bondedDevices
        .map { PairedDevice(it.address, it.name ?: it.address) }
        .sortedBy { it.name }

    fun host(
        mode: NearbyMode,
        session: NearbySession,
        onWaiting: (NearbyInvitation) -> Unit,
    ): NearbyChannel {
        val code = NearbyChannel.newCode()
        return when (mode) {
            NearbyMode.LAN -> {
                val local = localAddresses()
                check(local.isNotEmpty()) { "请先连上 Wi-Fi，或开启手机热点。" }
                val server = session.track(ServerSocket(0).apply { soTimeout = WAIT_MS })
                onWaiting(NearbyInvitation(code, local.map { "${it.hostAddress}:${server.localPort}" }))
                val socket = session.track(server.accept())
                check(socket.localAddress in local && isLocal(socket.inetAddress)) { "只接受局域网设备。" }
                socket.soTimeout = READ_MS
                NearbyChannel(socket.getInputStream(), socket.getOutputStream(), code, true)
            }
            NearbyMode.BLUETOOTH -> {
                val server = session.track(adapter().listenUsingRfcommWithServiceRecord("LightReader", SERVICE))
                onWaiting(NearbyInvitation(code))
                val socket = session.track(server.accept(WAIT_MS))
                NearbyChannel(socket.inputStream, socket.outputStream, code, true)
            }
        }
    }

    fun join(mode: NearbyMode, address: String, rawCode: String, session: NearbySession): NearbyChannel {
        val code = rawCode.filterNot { it.isWhitespace() || it == '-' }.uppercase(Locale.ROOT)
        require(code.matches(Regex("[23456789ABCDEFGHJKLMNPQRSTUVWXYZ]{16}"))) { "请核对 16 位连接码。" }
        return when (mode) {
            NearbyMode.LAN -> {
                val endpoint = parseEndpoint(address)
                val socket = session.track(Socket())
                socket.connect(endpoint, 12_000)
                socket.soTimeout = READ_MS
                NearbyChannel(socket.getInputStream(), socket.getOutputStream(), code, false)
            }
            NearbyMode.BLUETOOTH -> {
                val device = adapter().bondedDevices.firstOrNull { it.address == address }
                    ?: error("请先在系统蓝牙设置中配对，并选择另一台设备。")
                val socket = session.track(device.createRfcommSocketToServiceRecord(SERVICE))
                socket.connect()
                NearbyChannel(socket.inputStream, socket.outputStream, code, false)
            }
        }
    }

    private fun adapter() = run {
        check(hasBluetoothPermission()) { "请允许轻读连接附近的蓝牙设备。" }
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: error("这台设备不支持蓝牙。")
        check(adapter.isEnabled) { "请先打开蓝牙。" }
        adapter
    }

    private fun localAddresses(): List<InetAddress> =
        NetworkInterface.getNetworkInterfaces()?.let { Collections.list(it) }.orEmpty()
            .filter { it.isUp && !it.isLoopback && !it.isPointToPoint &&
                !it.name.startsWith("rmnet") && !it.name.startsWith("ccmni") }
            .sortedBy { !it.name.matches(Regex(".*(?:wlan|wifi|softap|ap[0-9]).*")) }
            .flatMap { Collections.list(it.inetAddresses).filter(::isLocal) }
            .distinct()

    companion object {
        private val SERVICE: UUID = UUID.fromString("4202d494-c6e7-4517-be3b-b3592e88c7da")
        private const val WAIT_MS = 180_000
        private const val READ_MS = 120_000

        private fun isLocal(address: InetAddress): Boolean =
            address is Inet4Address && (address.isSiteLocalAddress || address.isLinkLocalAddress)

        internal fun parseEndpoint(text: String): InetSocketAddress {
            val parts = text.trim().split(':')
            val octets = parts.first().split('.')
            val port = parts.getOrNull(1)?.toIntOrNull()
            val numbers = octets.map { it.toIntOrNull() }
            require(parts.size == 2 && port != null && port in 1..65535 && numbers.size == 4 &&
                octets.all { it.matches(Regex("[0-9]{1,3}")) } && numbers.all { it != null && it in 0..255 }) {
                "请输入等待设备显示的 IPv4 地址和端口。"
            }
            val address = InetAddress.getByAddress(numbers.map { checkNotNull(it).toByte() }.toByteArray())
            require(isLocal(address)) { "只能连接局域网 IPv4 地址。" }
            return InetSocketAddress(address, port)
        }
    }
}
