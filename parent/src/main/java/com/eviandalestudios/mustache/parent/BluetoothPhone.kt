package com.eviandalestudios.mustache.parent

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import com.eviandalestudios.mustache.link.Ble
import com.eviandalestudios.mustache.link.ChunkInput
import com.eviandalestudios.mustache.link.ChunkOutput
import com.eviandalestudios.mustache.link.Pairing
import com.eviandalestudios.mustache.link.Reply
import com.eviandalestudios.mustache.link.Request
import com.eviandalestudios.mustache.link.callOver
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Calls a player over Bluetooth Low Energy. Blocking: use it off the main thread. */
@SuppressLint("MissingPermission") // every way in checks allowed()
class BluetoothPhone(private val ctx: Context) {
    private val manager = ctx.getSystemService(BluetoothManager::class.java)
    /** Where each player answered last. Its address changes now and then, so this is only a first guess. */
    private val known = mutableMapOf<String, BluetoothDevice>()

    fun allowed() = POSSIBLE && PERMISSIONS.all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    fun call(p: Pairing, request: Request): Reply? {
        val adapter = manager?.adapter
        if (!allowed() || adapter == null || !adapter.isEnabled) return null
        known[p.player]?.let { d -> talk(d, p, request)?.let { return it }; known.remove(p.player) }

        val scanner = adapter.bluetoothLeScanner ?: return null
        val found = LinkedBlockingQueue<BluetoothDevice>()
        val callback = object : ScanCallback() { override fun onScanResult(t: Int, r: ScanResult) { found.offer(r.device) } }
        scanner.startScan(
            listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid.fromString(Ble.SERVICE)).build()),
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback,
        )
        try {
            val tried = mutableSetOf<String>()
            val until = System.nanoTime() + SCAN_MS * 1_000_000
            while (true) {
                val left = (until - System.nanoTime()) / 1_000_000
                val d = (if (left > 0) found.poll(left, TimeUnit.MILLISECONDS) else null) ?: return null
                // More than one player may be near. Only ours has the key.
                if (tried.add(d.address)) talk(d, p, request)?.let { known[p.player] = d; return it }
            }
        } finally { runCatching { scanner.stopScan(callback) } }
    }

    private fun talk(d: BluetoothDevice, p: Pairing, request: Request): Reply? {
        val input = ChunkInput()
        /** Every step of the connection reports here: true = go on. */
        val steps = LinkedBlockingQueue<Boolean>()
        var mtu = 23
        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
                if (state == BluetoothProfile.STATE_CONNECTED) steps.offer(true)
                else if (state == BluetoothProfile.STATE_DISCONNECTED) { steps.offer(false); input.end() }
            }
            override fun onMtuChanged(g: BluetoothGatt, m: Int, status: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS) mtu = m
                steps.offer(true)
            }
            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { steps.offer(status == BluetoothGatt.GATT_SUCCESS) }
            override fun onDescriptorWrite(g: BluetoothGatt, x: BluetoothGattDescriptor, status: Int) { steps.offer(status == BluetoothGatt.GATT_SUCCESS) }
            override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { steps.offer(status == BluetoothGatt.GATT_SUCCESS) }
            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) = input.add(value)
            @Deprecated("Android 12 and older")
            @Suppress("DEPRECATION")
            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) input.add(c.value)
            }
        }
        fun step(ms: Long = 5_000) = steps.poll(ms, TimeUnit.MILLISECONDS) == true

        val g = d.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE) ?: return null
        try {
            if (!step(8_000)) return null
            if (g.requestMtu(Ble.MTU) && !step()) return null
            if (!g.discoverServices() || !step()) return null
            val service = g.getService(UUID.fromString(Ble.SERVICE)) ?: return null
            val toPlayer = service.getCharacteristic(UUID.fromString(Ble.TO_PLAYER)) ?: return null
            val toPhone = service.getCharacteristic(UUID.fromString(Ble.TO_PHONE)) ?: return null
            g.setCharacteristicNotification(toPhone, true)
            val switch = toPhone.getDescriptor(UUID.fromString(Ble.NOTIFY_SWITCH)) ?: return null
            if (!write(g, switch) || !step()) return null
            val output = ChunkOutput({ Ble.pieceSize(mtu) }) { write(g, toPlayer, it) && step() }
            return callOver(input, output, p.id, p.key, request)
        } catch (_: Exception) {
            return null
        } finally {
            g.disconnect(); g.close()
        }
    }

    @Suppress("DEPRECATION")
    private fun write(g: BluetoothGatt, d: BluetoothGattDescriptor): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
        else { d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(d) }

    @Suppress("DEPRECATION")
    private fun write(g: BluetoothGatt, c: BluetoothGattCharacteristic, data: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            g.writeCharacteristic(c, data, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
        else { c.value = data; g.writeCharacteristic(c) }

    companion object {
        private const val SCAN_MS = 7_000L
        /** Android 11 and older count a Bluetooth scan as location, which this app doesn't ask for. They use Wi-Fi. */
        val POSSIBLE = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val PERMISSIONS = listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    }
}
