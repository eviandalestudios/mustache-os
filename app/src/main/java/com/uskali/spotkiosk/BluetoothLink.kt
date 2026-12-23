package com.uskali.spotkiosk

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import com.eviandalestudios.mustache.link.Answerer
import com.eviandalestudios.mustache.link.Ble
import com.eviandalestudios.mustache.link.ChunkInput
import com.eviandalestudios.mustache.link.ChunkOutput
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The parent phone over Bluetooth Low Energy, for when there's no shared Wi-Fi. No Android pairing:
 * the QR code's key protects it the same way as on the Wi-Fi. Permissions are granted by policy.
 */
@SuppressLint("MissingPermission")
class BluetoothLink(private val ctx: Context, private val answerer: Answerer) {
    private class Caller { val input = ChunkInput(); val sent = Semaphore(0); @Volatile var mtu = 23; var answering = false }

    private val manager = ctx.getSystemService(BluetoothManager::class.java)
    private val callers = ConcurrentHashMap<String, Caller>()
    private var server: BluetoothGattServer? = null
    val isOn get() = server != null

    private val toPhone = BluetoothGattCharacteristic(
        UUID.fromString(Ble.TO_PHONE), BluetoothGattCharacteristic.PROPERTY_NOTIFY, BluetoothGattCharacteristic.PERMISSION_READ,
    ).apply {
        addDescriptor(BluetoothGattDescriptor(UUID.fromString(Ble.NOTIFY_SWITCH),
            BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE))
    }

    private val advertising = object : AdvertiseCallback() {
        override fun onStartFailure(e: Int) { Log.w(AdminReceiver.TAG, "bluetooth advertise failed: $e") }
        override fun onStartSuccess(s: AdvertiseSettings?) { Log.i(AdminReceiver.TAG, "bluetooth link on") }
    }

    fun start() {
        if (isOn || problem(ctx) != null) return
        runCatching {
            val gatt = manager.openGattServer(ctx, callbacks) ?: return
            server = gatt
            gatt.addService(BluetoothGattService(UUID.fromString(Ble.SERVICE), BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
                addCharacteristic(BluetoothGattCharacteristic(UUID.fromString(Ble.TO_PLAYER),
                    BluetoothGattCharacteristic.PROPERTY_WRITE, BluetoothGattCharacteristic.PERMISSION_WRITE))
                addCharacteristic(toPhone)
            })
            manager.adapter.bluetoothLeAdvertiser.startAdvertising(
                AdvertiseSettings.Builder().setConnectable(true).setTimeout(0)
                    .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM).build(),
                AdvertiseData.Builder().addServiceUuid(ParcelUuid.fromString(Ble.SERVICE)).build(),
                advertising,
            )
        }.onFailure { Log.w(AdminReceiver.TAG, "bluetooth link: ${it.message}"); stop() }
    }

    fun stop() {
        runCatching { manager.adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertising) }
        runCatching { server?.close() }
        server = null
        callers.values.forEach { it.input.end() }
        callers.clear()
    }

    private val callbacks = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(d: BluetoothDevice, status: Int, state: Int) {
            if (state == BluetoothProfile.STATE_CONNECTED) callers[d.address] = Caller()
            else callers.remove(d.address)?.input?.end()
        }

        override fun onMtuChanged(d: BluetoothDevice, mtu: Int) { callers[d.address]?.mtu = mtu }

        override fun onNotificationSent(d: BluetoothDevice, status: Int) { callers[d.address]?.sent?.release() }

        override fun onCharacteristicWriteRequest(
            d: BluetoothDevice, id: Int, c: BluetoothGattCharacteristic, prepared: Boolean, reply: Boolean, offset: Int, value: ByteArray?,
        ) {
            val caller = callers[d.address]
            if (value != null && caller != null && !prepared) {
                caller.input.add(value)
                if (!caller.answering) { caller.answering = true; answer(d, caller) }
            }
            if (reply) server?.sendResponse(d, id, if (prepared) BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED else BluetoothGatt.GATT_SUCCESS, offset, null)
        }

        override fun onDescriptorWriteRequest(
            d: BluetoothDevice, id: Int, desc: BluetoothGattDescriptor, prepared: Boolean, reply: Boolean, offset: Int, value: ByteArray?,
        ) { if (reply) server?.sendResponse(d, id, BluetoothGatt.GATT_SUCCESS, offset, null) }
    }

    /** One call per connection, like on the Wi-Fi. */
    private fun answer(d: BluetoothDevice, caller: Caller) {
        thread(name = "parent-link-bluetooth", isDaemon = true) {
            var spoke = false
            val output = ChunkOutput({ Ble.pieceSize(caller.mtu) }) { spoke = true; send(d, caller, it) }
            runCatching { answerer.answer(caller.input, output) }
            // The phone hangs up when it has everything. If it doesn't, or isn't ours, we do.
            if (spoke) Thread.sleep(3_000)
            if (callers[d.address] === caller) runCatching { server?.cancelConnection(d) }
        }
    }

    private fun send(d: BluetoothDevice, caller: Caller, piece: ByteArray): Boolean {
        val gatt = server ?: return false
        caller.sent.drainPermits()
        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            gatt.notifyCharacteristicChanged(d, toPhone, false, piece) == BluetoothStatusCodes.SUCCESS
        else @Suppress("DEPRECATION") synchronized(toPhone) {
            toPhone.value = piece
            gatt.notifyCharacteristicChanged(d, toPhone, false)
        }
        return ok && caller.sent.tryAcquire(8, TimeUnit.SECONDS)
    }

    companion object {
        /** In words for the parent; null when Bluetooth can be used. */
        fun problem(ctx: Context): String? {
            val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
            return when {
                adapter == null -> "This player has no Bluetooth."
                !adapter.isEnabled -> "Bluetooth is off on the player."
                adapter.bluetoothLeAdvertiser == null -> "This player's Bluetooth can't do this. Use Wi-Fi."
                else -> null
            }
        }
    }
}
