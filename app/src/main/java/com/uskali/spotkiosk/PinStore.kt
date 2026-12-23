package com.uskali.spotkiosk

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.util.Base64
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import com.eviandalestudios.mustache.link.LogEvent
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Salted PBKDF2 PIN with exponential lockout. There is no default PIN. */
object PinStore {
    private const val ITERATIONS = 120_000
    private const val FREE_TRIES = 5
    private const val BASE_LOCK_MS = 30_000L
    private const val MAX_LOCK_MS = 60 * 60 * 1000L

    fun hasPin(ctx: Context) = Prefs(ctx).pinHash != null

    fun set(ctx: Context, pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val p = Prefs(ctx)
        p.pinSalt = b64(salt)
        p.pinHash = b64(hash(pin, salt))
        p.fails = 0
        p.lockUntil = 0L
    }

    /**
     * After a reboot the old elapsedRealtime() deadline is meaningless (the clock restarts at 0),
     * which could leave a parent locked out for as long as the player had been on. Restart the
     * current lockout step from now instead: a reboot neither shortens nor stretches it.
     */
    fun onBoot(ctx: Context) {
        val p = Prefs(ctx)
        if (p.fails >= FREE_TRIES) p.lockUntil = SystemClock.elapsedRealtime() + lockMs(p.fails)
    }

    /** Remaining lockout in ms (0 = may try). Never more than the current step. */
    fun lockedForMs(ctx: Context): Long {
        val p = Prefs(ctx)
        if (p.fails < FREE_TRIES) return 0L
        return (p.lockUntil - SystemClock.elapsedRealtime()).coerceIn(0L, lockMs(p.fails))
    }

    fun check(ctx: Context, pin: String): Boolean {
        val p = Prefs(ctx)
        val hash = p.pinHash ?: return false
        val salt = p.pinSalt ?: return false
        if (lockedForMs(ctx) > 0) return false
        if (MessageDigest.isEqual(hash(pin, unb64(salt)), unb64(hash))) {
            p.fails = 0; p.lockUntil = 0L
            return true
        }
        Controls.log(ctx, LogEvent.Kind.WRONG_PIN)
        val fails = p.fails + 1
        p.fails = fails
        if (fails >= FREE_TRIES) p.lockUntil = SystemClock.elapsedRealtime() + lockMs(fails)
        return false
    }

    private fun lockMs(fails: Int): Long =
        (BASE_LOCK_MS shl (fails - FREE_TRIES).coerceIn(0, 20)).coerceAtMost(MAX_LOCK_MS)

    private fun hash(pin: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, 256)).encoded

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)
}

/**
 * The grown-ups PIN dialog (keypad + 6 dots), shared by KioskActivity and AdminActivity.
 * Call dismiss() from onDestroy.
 */
class PinDialogs(private val activity: Activity) {
    private var open: Dialog? = null
    val isOpen get() = open?.isShowing == true

    fun dismiss() { open?.dismiss(); open = null }

    /** Verify the PIN, or (first run) make the grown-up set one; then run [onOk]. */
    fun unlock(title: String, onOk: () -> Unit) {
        if (!PinStore.hasPin(activity)) { setNew(onOk); return }
        val locked = PinStore.lockedForMs(activity)
        if (locked > 0) { toast("Too many tries. Wait ${seconds(locked)} seconds."); return }
        ask(title, "Grown-ups only") { pin ->
            if (PinStore.check(activity, pin)) { onOk(); null }
            else {
                val l = PinStore.lockedForMs(activity)
                if (l > 0) { toast("Too many tries. Wait ${seconds(l)} seconds."); CLOSE }
                else "Wrong PIN. Try again."
            }
        }
    }

    /** Enter a new 6-digit PIN twice, store it, then run [onDone]. */
    fun setNew(onDone: () -> Unit) {
        ask("Set a grown-ups PIN", "Pick 6 digits you'll remember.\nYou'll need them to get back here.") { first ->
            activity.window.decorView.post {
                ask("Set a grown-ups PIN", "Enter the same 6 digits again.") { second ->
                    if (second != first) "Those didn't match. Enter it again."
                    else { PinStore.set(activity, first); onDone(); null }
                }
            }
            null
        }
    }

    /**
     * Keypad dialog. [onEntered] gets the 6 digits and returns null to close, [CLOSE] to close
     * quietly, or an error to show while the dialog stays open for another try.
     */
    private fun ask(title: String, message: String, onEntered: (String) -> String?) {
        dismiss()
        val view = activity.layoutInflater.inflate(R.layout.dialog_pin, null)
        val msg = view.findViewById<TextView>(R.id.pin_message)
        view.findViewById<TextView>(R.id.pin_title).text = title
        msg.text = message
        val dots = DOTS.map { view.findViewById<View>(it) }
        val entered = StringBuilder()
        val dialog = Dialog(activity).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(view)
            setCancelable(true)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window?.setLayout(
                (activity.resources.displayMetrics.widthPixels * 0.88f).toInt(),
                WindowManager.LayoutParams.WRAP_CONTENT
            )
        }
        fun draw() = dots.forEachIndexed { i, d ->
            d.setBackgroundResource(if (i < entered.length) R.drawable.pin_dot_on else R.drawable.pin_dot_off)
        }
        fun press(digit: Char) {
            if (entered.length >= PIN_LENGTH) return
            entered.append(digit); draw()
            if (entered.length < PIN_LENGTH) return
            val pin = entered.toString()
            view.postDelayed({
                if (!dialog.isShowing) return@postDelayed
                when (val error = onEntered(pin)) {
                    null, CLOSE -> if (open === dialog) dismiss() else dialog.dismiss()
                    else -> {
                        entered.clear(); draw()
                        msg.text = error
                        msg.setTextColor(activity.getColor(R.color.mo_danger))
                    }
                }
            }, 120)
        }
        KEYS.forEachIndexed { d, id -> view.findViewById<View>(id).setOnClickListener { press('0' + d) } }
        view.findViewById<View>(R.id.key_back).setOnClickListener {
            if (entered.isNotEmpty()) { entered.setLength(entered.length - 1); draw() }
        }
        view.findViewById<View>(R.id.key_cancel).setOnClickListener { dismiss() }
        draw()
        open = dialog
        dialog.show()
    }

    private fun toast(msg: String) = Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
    private fun seconds(ms: Long) = (ms + 999) / 1000

    companion object {
        const val PIN_LENGTH = 6
        private val DOTS = listOf(R.id.dot_0, R.id.dot_1, R.id.dot_2, R.id.dot_3, R.id.dot_4, R.id.dot_5)
        private val KEYS = listOf(R.id.key_0, R.id.key_1, R.id.key_2, R.id.key_3, R.id.key_4,
            R.id.key_5, R.id.key_6, R.id.key_7, R.id.key_8, R.id.key_9)
        /** Returned by an ask() callback to close without running anything else. */
        const val CLOSE = "\u0000close"
    }
}
