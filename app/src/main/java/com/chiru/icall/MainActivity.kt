/package com.chiru.icall

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

object CallManager {
    var call: Call? = null
    var service: CallService? = null
    var onChange: (() -> Unit)? = null

    fun notifyChange() { onChange?.invoke() }
    fun answer() { call?.answer(VideoProfile.STATE_AUDIO_ONLY) }
    fun hangup() {
        val c = call ?: return
        if (c.state == Call.STATE_RINGING) c.reject(false, null) else c.disconnect()
    }
}

class CallService : InCallService() {
    private val cb = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            if (state != Call.STATE_RINGING) nm().cancel(1)
            CallManager.notifyChange()
        }
    }

    private fun nm() = getSystemService(NOTIFICATION_SERVICE) as NotificationManager

    override fun onCreate() {
        super.onCreate()
        CallManager.service = this
    }

    override fun onCallAdded(call: Call) {
        CallManager.call = call
        call.registerCallback(cb)
        val intent = Intent(this, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (call.state == Call.STATE_RINGING) {
            val ch = NotificationChannel("calls", "Incoming calls", NotificationManager.IMPORTANCE_HIGH)
            ch.setSound(null, null)
            nm().createNotificationChannel(ch)
            val pi = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            val n = Notification.Builder(this, "calls")
                .setSmallIcon(android.R.drawable.sym_call_incoming)
                .setContentTitle("Incoming call")
                .setCategory(Notification.CATEGORY_CALL)
                .setFullScreenIntent(pi, true)
                .setOngoing(true)
                .build()
            nm().notify(1, n)
        }
        startActivity(intent)
        CallManager.notifyChange()
    }

    override fun onCallRemoved(call: Call) {
        call.unregisterCallback(cb)
        CallManager.call = null
        nm().cancel(1)
        CallManager.notifyChange()
    }

    override fun onDestroy() {
        CallManager.service = null
        super.onDestroy()
    }
}

class MainActivity : Activity() {
    private lateinit var number: EditText

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        requestPermissions(arrayOf(
            Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_PHONE_STATE, Manifest.permission.POST_NOTIFICATIONS), 1)
        val p = (24 * resources.displayMetrics.density).toInt()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(p, p * 3, p, p)
            setBackgroundColor(Color.BLACK)
        }
        col.addView(TextView(this).apply { text = "iCall"; textSize = 32f; setTextColor(Color.WHITE) })
        col.addView(Button(this).apply {
            text = "Set as default Phone app"
            setOnClickListener { askRole() }
        })
        number = EditText(this).apply {
            hint = "Number"; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
            inputType = android.text.InputType.TYPE_CLASS_PHONE
        }
        col.addView(number)
        col.addView(Button(this).apply { text = "Call"; setOnClickListener { dial() } })
        setContentView(col)
        if (intent?.action == Intent.ACTION_DIAL) intent.data?.let { number.setText(it.schemeSpecificPart) }
    }

    private fun askRole() {
        val rm = getSystemService(RoleManager::class.java)
        if (rm.isRoleAvailable(RoleManager.ROLE_DIALER) && !rm.isRoleHeld(RoleManager.ROLE_DIALER)) {
            startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_DIALER), 7)
        } else Toast.makeText(this, "Already default / not available", Toast.LENGTH_SHORT).show()
    }

    private fun dial() {
        val n = number.text.toString()
        if (n.isBlank()) return
        try {
            (getSystemService(TELECOM_SERVICE) as TelecomManager).placeCall(Uri.fromParts("tel", n, null), null)
        } catch (e: SecurityException) {
            Toast.makeText(this, "Allow Phone permission first", Toast.LENGTH_SHORT).show()
        }
    }
}

class CallActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var muted = false
    private var speaker = false
    private var statusView: TextView? = null
    private val ticker = object : Runnable {
        override fun run() { updateStatus(); handler.postDelayed(this, 1000) }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        (getSystemService(KEYGUARD_SERVICE) as KeyguardManager).requestDismissKeyguard(this, null)
        window.statusBarColor = Color.TRANSPARENT
        CallManager.onChange = { runOnUiThread { render() } }
        render()
    }

    override fun onNewIntent(intent: Intent?) { super.onNewIntent(intent); render() }

    override fun onDestroy() {
        CallManager.onChange = null
        handler.removeCallbacks(ticker)
        super.onDestroy()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun render() {
        val call = CallManager.call
        if (call == null) { finishAndRemoveTask(); return }
        handler.removeCallbacks(ticker)
        val root = FrameLayout(this)
        root.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.parseColor("#3A4A66"), Color.parseColor("#0B0F1A")))
        val name = lookupName(call.details.handle?.schemeSpecificPart)
        if (call.state == Call.STATE_RINGING) incoming(root, name) else ongoing(root, name)
        setContentView(root)
    }

    private fun label(t: String, size: Float, bold: Boolean = false, alpha: Float = 1f) =
        TextView(this).apply {
            text = t; textSize = size; setTextColor(Color.WHITE); this.alpha = alpha
            gravity = Gravity.CENTER
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    private fun circleBtn(glyph: String, caption: String, bg: Int, fg: Int, sizeDp: Int,
                          rot: Float = 0f, onClick: () -> Unit): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        col.addView(TextView(this).apply {
            text = glyph; textSize = sizeDp / 2.6f; setTextColor(fg); gravity = Gravity.CENTER; rotation = rot
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg) }
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
            setOnClickListener { onClick() }
        })
        if (caption.isNotEmpty()) col.addView(label(caption, 13f).apply { setPadding(0, dp(8), 0, 0) })
        return col
    }

    private fun row(vararg v: View): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        v.forEach { addView(it, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)) }
        setPadding(0, dp(12), 0, dp(12))
    }

    private fun incoming(root: FrameLayout, name: String) {
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(120), 0, 0)
        }
        top.addView(label(name, 34f, true))
        top.addView(label("mobile", 18f, false, 0.7f))
        root.addView(top, FrameLayout.LayoutParams(-1, -2))

        val glass = Color.parseColor("#33FFFFFF")
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(36), 0, dp(36), dp(64))
        }
        bottom.addView(row(
            circleBtn("⏰", "Remind Me", glass, Color.WHITE, 56) { CallManager.hangup() },
            circleBtn("💬", "Message", glass, Color.WHITE, 56) { CallManager.hangup() }))
        bottom.addView(row(
            circleBtn("✆", "Decline", Color.parseColor("#FF3B30"), Color.WHITE, 76, 135f) { CallManager.hangup() },
            circleBtn("✆", "Accept", Color.parseColor("#34C759"), Color.WHITE, 76) { CallManager.answer() }))
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
    }

    private fun ongoing(root: FrameLayout, name: String) {
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(110), 0, 0)
        }
        top.addView(label(name, 34f, true))
        statusView = label("", 18f, false, 0.7f)
        top.addView(statusView)
        root.addView(top, FrameLayout.LayoutParams(-1, -2))

        val glass = Color.parseColor("#33FFFFFF")
        fun tog(on: Boolean) = if (on) Color.WHITE else glass
        fun tfg(on: Boolean) = if (on) Color.BLACK else Color.WHITE
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(28), 0, dp(28), dp(56))
        }
        bottom.addView(row(
            circleBtn("🎤", "mute", tog(muted), tfg(muted), 72) {
                muted = !muted; CallManager.service?.setMuted(muted); render() },
            circleBtn("⌨", "keypad", glass, Color.WHITE, 72) {},
            circleBtn("🔊", "speaker", tog(speaker), tfg(speaker), 72) {
                speaker = !speaker
                CallManager.service?.setAudioRoute(
                    if (speaker) CallAudioState.ROUTE_SPEAKER else CallAudioState.ROUTE_EARPIECE)
                render() }))
        bottom.addView(row(
            circleBtn("＋", "add call", glass, Color.WHITE, 72) {},
            circleBtn("🎥", "FaceTime", glass, Color.WHITE, 72) {},
            circleBtn("👤", "contacts", glass, Color.WHITE, 72) {}))
        bottom.addView(row(
            View(this),
            circleBtn("✆", "", Color.parseColor("#FF3B30"), Color.WHITE, 76, 135f) { CallManager.hangup() },
            View(this)))
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        updateStatus()
        handler.postDelayed(ticker, 1000)
    }

    private fun updateStatus() {
        val call = CallManager.call ?: return
        statusView?.text = when (call.state) {
            Call.STATE_ACTIVE -> {
                val t = call.details.connectTimeMillis
                val s = if (t > 0) ((System.currentTimeMillis() - t) / 1000).toInt() else 0
                "%d:%02d".format(s / 60, s % 60)
            }
            Call.STATE_HOLDING -> "on hold"
            else -> "calling…"
        }
    }

    private fun lookupName(number: String?): String {
        if (number.isNullOrEmpty()) return "Unknown"
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return number
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) return it.getString(0)
        }
        return number
    }
}
