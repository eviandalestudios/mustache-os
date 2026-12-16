package com.uskali.spotkiosk

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import android.text.InputFilter
import android.text.InputType
import android.util.Base64
import android.view.WindowManager
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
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

    /** Remaining lockout in ms (0 = may try). Clamped so a reboot can't extend it. */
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

/** PIN dialogs shared by KioskActivity and AdminActivity. Call dismiss() from onDestroy. */
class PinDialogs(private val activity: Activity) {
    private var open: AlertDialog? = null

    fun dismiss() { open?.dismiss(); open = null }

    /** Verify the PIN, or (first run) make the user set one; then run [onOk]. */
    fun unlock(title: String, onOk: () -> Unit) {
        if (!PinStore.hasPin(activity)) { setNew(onOk); return }
        val locked = PinStore.lockedForMs(activity)
        if (locked > 0) { info(title, "Locked for ${seconds(locked)} s"); return }
        ask(title, null) { pin ->
            if (PinStore.check(activity, pin)) onOk()
            else {
                val l = PinStore.lockedForMs(activity)
                toast(if (l > 0) "Locked for ${seconds(l)} s" else "Wrong PIN")
            }
        }
    }

    /** Enter a new 6-digit PIN twice, store it, then run [onDone]. */
    fun setNew(onDone: () -> Unit) {
        ask("Set a PIN", "Choose a 6-digit PIN") { first ->
            if (first.length != 6 || !first.all(Char::isDigit)) { toast("PIN must be 6 digits"); return@ask }
            ask("Set a PIN", "Enter it again") { second ->
                if (second != first) toast("PINs didn't match")
                else { PinStore.set(activity, first); onDone() }
            }
        }
    }

    private fun ask(title: String, message: String?, onEntered: (String) -> Unit) {
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(8))
            hint = "PIN"
        }
        show(
            AlertDialog.Builder(activity).setTitle(title).setMessage(message).setView(input)
                .setPositiveButton("OK") { _, _ -> onEntered(input.text.toString()) }
                .setNegativeButton("Cancel", null)
        ) { it.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE) }
        input.requestFocus()
    }

    private fun info(title: String, message: String) =
        show(AlertDialog.Builder(activity).setTitle(title).setMessage(message).setPositiveButton("OK", null))

    private fun show(b: AlertDialog.Builder, before: (AlertDialog) -> Unit = {}) {
        dismiss()
        open = b.create().also { before(it); it.show() }
    }

    private fun toast(msg: String) = Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
    private fun seconds(ms: Long) = (ms + 999) / 1000
}
