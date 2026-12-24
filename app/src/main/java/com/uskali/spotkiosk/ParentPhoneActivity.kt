package com.uskali.spotkiosk

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.text.DateFormat
import java.util.Date

/** Maintenance > Parent phone. The code on this screen hands one phone the key to this player. */
class ParentPhoneActivity : KioskScreen() {
    private val handler = Handler(Looper.getMainLooper())
    private var dialog: AlertDialog? = null
    private var tries = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_parent_phone)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) // time to find the other phone
        findViewById<View>(R.id.btn_done).setOnClickListener { finish() }
    }

    // The screen stays on while the code shows. Left alone it would show a working code, and the
    // list of phones with its Remove buttons, to whoever comes by.
    override val idleCloseMs: Long get() = IDLE_CLOSE_MS

    override fun onStart() {
        super.onStart()
        refresh = { stayOpen(); offer() }
        tries = 0
        offer()
    }

    override fun onStop() {
        super.onStop()
        refresh = null
        handler.removeCallbacksAndMessages(null)
        Controls.endPairing()
        GuardService.sync(this) // no phone paired: nothing keeps running
        GuardService.poke()
        if (!isChangingConfigurations) finish() // it's behind the PIN, like Maintenance
    }

    override fun onDestroy() { dialog?.dismiss(); super.onDestroy() }

    private fun offer() {
        showPhones()
        val text = findViewById<TextView>(R.id.pair_text)
        val qr = findViewById<ImageView>(R.id.qr)
        qr.visibility = View.INVISIBLE
        if (!Kiosk.isOwner(this)) { text.text = "Mustache OS isn't in charge of this player yet, so it can't enforce rules."; return }
        var pairing = Controls.offerPairing(this, GuardService.port)
        GuardService.sync(this)
        GuardService.poke() // Bluetooth on while the code shows
        if (GuardService.port == 0 && tries++ < 20) { text.text = "One moment..."; handler.postDelayed({ offer() }, 250); return }
        val bluetooth = BluetoothLink.problem(this) == null
        if (pairing.hosts.isEmpty() && !bluetooth) {
            text.text = "Connect this player to your home Wi-Fi or turn on its Bluetooth, then open this page again."
            return
        }
        pairing = pairing.copy(port = GuardService.port)
        text.text = "On your phone, open Mustache OS Parent Controls and tap Scan the code. " +
            (if (bluetooth) "Being on the same Wi-Fi is best; Bluetooth works too.\n\n" else "Both need to be on the same Wi-Fi.\n\n") +
            "Only scan it with a phone you trust: it can then control this player."
        qr.setImageBitmap(qrCode(pairing.encode()))
        qr.visibility = View.VISIBLE
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ offer() }, 9 * 60_000L) // the code expires after 10 minutes
    }

    private fun showPhones() {
        val list = findViewById<LinearLayout>(R.id.phones)
        list.removeAllViews()
        val phones = Controls.phones(this)
        findViewById<View>(R.id.phones_title).visibility = if (phones.isEmpty()) View.GONE else View.VISIBLE
        for (p in phones) {
            val row = layoutInflater.inflate(R.layout.connect_row, list, false)
            row.findViewById<TextView>(R.id.row_title).text = p.name
            row.findViewById<TextView>(R.id.row_hint).text =
                "Added ${DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(p.added))}. Tap to remove."
            row.setOnClickListener { confirmRemove(p, phones.size == 1) }
            list.addView(row)
        }
    }

    private fun confirmRemove(p: Phone, last: Boolean) {
        dialog?.dismiss()
        dialog = showDialog(AlertDialog.Builder(this).setTitle("Remove ${p.name}?")
            .setMessage(if (last) "It can't control this player any more. The time limits, bedtime, app choices and activity log on this player are cleared."
                else "It can't control this player any more. The rules stay.")
            .setPositiveButton("Remove") { _, _ -> Controls.removePhone(this, p.id); offer() }
            .setNegativeButton("Cancel", null))
    }

    private fun qrCode(text: String): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 4, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M))
        val scale = (250 * resources.displayMetrics.density / m.width).toInt().coerceAtLeast(1)
        val size = m.width * scale
        val px = IntArray(size * size) { i -> if (m.get((i % size) / scale, (i / size) / scale)) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }

    companion object {
        private const val IDLE_CLOSE_MS = 10 * 60_000L

        /** Set while this screen shows: a phone has just been added. */
        var refresh: (() -> Unit)? = null
    }
}
