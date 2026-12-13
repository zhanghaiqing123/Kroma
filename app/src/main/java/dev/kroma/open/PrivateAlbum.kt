package dev.kroma.open

import android.app.Activity
import android.app.AlertDialog
import android.os.Build
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import java.io.File
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import org.json.JSONObject

/**
 * 隐私相册：指纹优先，密码兜底。
 * 隐私条目存在同一个 history 目录，meta 里 private=true，普通列表/筛选/多选都看不到它们。
 */
object PrivateAlbum {
    private fun p(ctx: android.content.Context) = ctx.getSharedPreferences("kroma", android.content.Context.MODE_PRIVATE)
    fun enabled(ctx: android.content.Context) = p(ctx).getBoolean("priv_enabled", false)
    fun setEnabled(ctx: android.content.Context, v: Boolean) { p(ctx).edit().putBoolean("priv_enabled", v).apply() }
    fun hasPin(ctx: android.content.Context) = !p(ctx).getString("priv_pin", "").isNullOrEmpty()

    /** 进入 NSFW 分类要验证 */
    fun nsfwLock(ctx: android.content.Context) = p(ctx).getBoolean("nsfw_lock", false)
    fun setNsfwLock(ctx: android.content.Context, v: Boolean) { p(ctx).edit().putBoolean("nsfw_lock", v).apply() }
    /** NSFW 图片只在 NSFW 分类（和隐私相册）里可见 */
    fun nsfwOnly(ctx: android.content.Context) = p(ctx).getBoolean("nsfw_only", false)
    fun setNsfwOnly(ctx: android.content.Context, v: Boolean) { p(ctx).edit().putBoolean("nsfw_only", v).apply() }

    /** PBKDF2-SHA256，存 salt:hash */
    fun setPin(ctx: android.content.Context, pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = hash(pin, salt)
        p(ctx).edit().putString("priv_pin", salt.joinToString(",") { (it.toInt() and 0xFF).toString() } + ":" + hash).apply()
    }

    fun checkPin(ctx: android.content.Context, pin: String): Boolean {
        val raw = p(ctx).getString("priv_pin", "") ?: return false
        val parts = raw.split(":")
        if (parts.size != 2) return false
        val salt = parts[0].split(",").filter { it.isNotEmpty() }.map { it.toInt().toByte() }.toByteArray()
        return hash(pin, salt) == parts[1]
    }

    private fun hash(pin: String, salt: ByteArray): String {
        val spec = PBEKeySpec(pin.toCharArray(), salt, 120_000, 256)
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return key.joinToString("") { "%02x".format(it) }
    }

    fun markPrivate(f: File, v: Boolean) {
        runCatching {
            val j = History.meta(f).put("private", v)
            File(f.parentFile, f.nameWithoutExtension + ".json").writeText(j.toString())
            History.invalidate()
        }
    }

    fun isPrivate(f: File) = History.meta(f).optBoolean("private", false)

    /** 指纹优先；取消/没有指纹/失败 → 密码对话框。每次进入都要验证，不留“已验证”状态。 */
    fun askAuth(act: Activity, onOk: () -> Unit) {
        if (Build.VERSION.SDK_INT < 28) { askPin(act, onOk); return }
        val ex = java.util.concurrent.Executor { r -> act.runOnUiThread(r) }
        var fellBack = false
        val started = runCatching {
            val bp = android.hardware.biometrics.BiometricPrompt.Builder(act)
                .setTitle(act.getString(R.string.priv_title))
                .setNegativeButton(act.getString(R.string.priv_use_pin), ex) { _, _ -> fellBack = true; askPin(act, onOk) }
                .build()
            bp.authenticate(android.os.CancellationSignal(), ex,
                object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(r: android.hardware.biometrics.BiometricPrompt.AuthenticationResult) { onOk() }
                    override fun onAuthenticationFailed() { }
                    override fun onAuthenticationError(code: Int, msg: CharSequence?) {
                        if (fellBack) return
                        when (code) {
                            android.hardware.biometrics.BiometricPrompt.BIOMETRIC_ERROR_NO_BIOMETRICS,
                            android.hardware.biometrics.BiometricPrompt.BIOMETRIC_ERROR_HW_NOT_PRESENT,
                            android.hardware.biometrics.BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE -> askPin(act, onOk)
                        }
                    }
                })
            true
        }.getOrDefault(false)
        if (!started) askPin(act, onOk)
    }

    /** 密码对话框（明文显示，便于核对） */
    fun askPin(act: Activity, onOk: () -> Unit) {
        if (!hasPin(act)) { Toast.makeText(act, act.getString(R.string.priv_no_pin), Toast.LENGTH_LONG).show(); return }
        val et = pinField(act, act.getString(R.string.priv_enter_pin))
        AlertDialog.Builder(act).setTitle(act.getString(R.string.priv_enter_pin)).setView(et)
            .setPositiveButton("OK") { _, _ ->
                if (checkPin(act, et.text.toString().trim())) onOk()
                else Toast.makeText(act, act.getString(R.string.priv_wrong_pin), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(act.getString(R.string.cancel), null)
            .show().also { it.setCanceledOnTouchOutside(false) }
    }

    /** 设置密码：明文显示两个输入框，两次一致才算 */
    fun setPinDialog(act: Activity, after: () -> Unit) {
        val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(act, 20), dp(act, 10), dp(act, 20), dp(act, 6)) }
        val et1 = pinField(act, act.getString(R.string.priv_pin_new))
        val et2 = pinField(act, act.getString(R.string.priv_pin_again))
        box.addView(et1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        box.addView(et2, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        AlertDialog.Builder(act).setTitle(act.getString(R.string.priv_set_pin)).setView(box)
            .setPositiveButton("OK") { _, _ ->
                val a = et1.text.toString().trim(); val b = et2.text.toString().trim()
                when {
                    a.length !in 4..6 -> Toast.makeText(act, act.getString(R.string.priv_pin_hint), Toast.LENGTH_SHORT).show()
                    a != b -> Toast.makeText(act, act.getString(R.string.priv_pin_mismatch), Toast.LENGTH_SHORT).show()
                    else -> { setPin(act, a); Toast.makeText(act, act.getString(R.string.priv_pin_saved), Toast.LENGTH_SHORT).show(); after() }
                }
            }
            .setNegativeButton(act.getString(R.string.cancel), null)
            .show().also { it.setCanceledOnTouchOutside(false) }
    }

    /** 改密码：先验旧密码，再设新密码 */
    fun changePinDialog(act: Activity, after: () -> Unit) {
        if (!hasPin(act)) { setPinDialog(act, after); return }
        askPin(act) { setPinDialog(act, after) }
    }

    private fun dp(act: Activity, v: Int): Int = (v * act.resources.displayMetrics.density).toInt()

    /** 明文的密码输入框 */
    private fun pinField(act: Activity, hint: String): EditText = EditText(act).apply {
        this.hint = hint
        inputType = InputType.TYPE_CLASS_NUMBER          // 明文，不隐藏
        setSingleLine()
        setTextSize(16f)
        gravity = Gravity.CENTER
        setPadding(dp(act, 14), dp(act, 10), dp(act, 14), dp(act, 10))
    }
}
