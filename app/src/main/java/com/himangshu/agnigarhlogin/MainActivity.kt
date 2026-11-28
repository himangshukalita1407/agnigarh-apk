package com.himangshu.agnigarhlogin

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var cfg: Config
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var userTv: TextView
    private lateinit var statusTv: TextView
    private lateinit var timerTv: TextView
    private lateinit var expireTv: TextView
    private lateinit var lastTv: TextView
    private lateinit var historyTv: TextView
    private lateinit var logoutBtn: Button
    private var settingsOpen = false
    private val logo: Bitmap? by lazy { loadLogo() }

    private val tick = object : Runnable {
        override fun run() {
            update()
            ui.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = Config(this)
        setContentView(buildUi())
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        if (!cfg.hasCreds) openSettings(firstRun = true)
        else LoginService.send(this, LoginService.ACTION_START)
    }

    override fun onResume() {
        super.onResume()
        ui.post(tick)
    }

    override fun onPause() {
        ui.removeCallbacks(tick)
        super.onPause()
    }

    // ------------------------------------------------------------------ UI --
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun label(size: Float, color: Int = Color.parseColor("#666666"), bold: Boolean = false) =
        TextView(this).apply {
            textSize = size
            setTextColor(color)
            gravity = Gravity.CENTER
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun button(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            .apply { setMargins(dp(3), 0, dp(3), 0) }
    }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        views.forEach { addView(it) }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) }
    }

    private fun buildUi(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        logo?.let {
            head.addView(ImageView(this).apply {
                setImageBitmap(it)
                adjustViewBounds = true
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { rightMargin = dp(10) }
            })
        }
        head.addView(label(20f, Color.BLACK, bold = true).apply { text = "IITG Agnigarh Auto-Login" })
        col.addView(head)

        userTv = label(13f); col.addView(userTv)
        statusTv = label(17f, bold = true).apply { setPadding(0, dp(18), 0, 0) }; col.addView(statusTv)
        col.addView(label(13f).apply { text = "Next refresh in"; setPadding(0, dp(18), 0, 0) })
        timerTv = label(56f, Color.BLACK, bold = true).apply {
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            text = "--:--"
        }
        col.addView(timerTv)
        expireTv = label(13f); col.addView(expireTv)
        lastTv = label(13f).apply { setPadding(0, dp(4), 0, dp(14)) }; col.addView(lastTv)

        logoutBtn = button("Logout") { toggleLogin() }
        col.addView(row(button("Refresh now") { refreshNow() }, logoutBtn))
        col.addView(row(button("Settings") { openSettings() }, button("About") { showAbout() },
            button("Exit") { exitDialog() }))

        historyTv = label(12f, Color.parseColor("#888888")).apply {
            gravity = Gravity.START
            setPadding(0, dp(16), 0, 0)
        }
        col.addView(historyTv)
        return ScrollView(this).apply { addView(col) }
    }

    private fun fmt(sec: Long) = String.format("%02d:%02d", sec / 60, sec % 60)

    private fun update() {
        userTv.text = "User: ${cfg.username}"
        statusTv.text = if (State.running || State.paused) State.status else "Not running"
        statusTv.setTextColor(State.color)
        val last = State.lastRefresh
        if (last > 0 && !State.paused) {
            val el = System.currentTimeMillis() - last
            val left = maxOf(0L, (cfg.periodMs - el) / 1000)
            val exp = maxOf(0L, (cfg.refreshSeconds * 1000L - el) / 1000)
            timerTv.text = fmt(left)
            timerTv.setTextColor(if (left <= 60) State.RED else Color.BLACK)
            expireTv.text = "Session expires in ${fmt(exp)}"
        } else {
            timerTv.text = "--:--"
            timerTv.setTextColor(Color.BLACK)
            expireTv.text = ""
        }
        lastTv.text = "Last login/refresh: ${State.lastLoginTxt}"
        historyTv.text = State.history.joinToString("\n")
        logoutBtn.text = if (State.paused) "Login" else "Logout"
        if (State.needSetup && !settingsOpen) {
            State.needSetup = false
            Toast.makeText(this, "Agnigarh rejected your username/password", Toast.LENGTH_LONG).show()
            openSettings()
        }
    }

    // ------------------------------------------------------------- actions --
    private fun refreshNow() {
        if (State.paused) return
        LoginService.send(this, LoginService.ACTION_REFRESH)
    }

    private fun toggleLogin() {
        LoginService.send(this, if (State.paused) LoginService.ACTION_LOGIN else LoginService.ACTION_LOGOUT)
    }

    private fun exitDialog() {
        AlertDialog.Builder(this)
            .setTitle("Close auto-login?")
            .setMessage("Closing this screen with Back keeps auto-login running in the background.\n\n" +
                    "Do you want to stop it completely?")
            .setPositiveButton("Log out & stop") { _, _ ->
                LoginService.send(this, LoginService.ACTION_STOP_LOGOUT); finish()
            }
            .setNeutralButton("Stop, stay logged in") { _, _ ->
                LoginService.send(this, LoginService.ACTION_STOP); finish()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openSettings(firstRun: Boolean = false) {
        settingsOpen = true
        val pad = dp(20)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8), pad, 0)
        }
        fun field(title: String, value: String, type: Int): EditText {
            box.addView(TextView(this@MainActivity).apply { text = title; setPadding(0, dp(8), 0, 0) })
            val e = EditText(this@MainActivity)
            e.hint = title
            e.setText(value)
            e.inputType = type
            box.addView(e)
            return e
        }
        val user = field("Username", cfg.username, InputType.TYPE_CLASS_TEXT)
        val pass = field("Password", cfg.password,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val url = field("Portal URL", cfg.portalUrl, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val secs = field("Refresh every (s)", cfg.refreshSeconds.toString(), InputType.TYPE_CLASS_NUMBER)
        val boot = CheckBox(this).apply { text = "Start when phone starts"; isChecked = cfg.startOnBoot }
        box.addView(boot)

        val dlg = AlertDialog.Builder(this)
            .setTitle("Agnigarh auto-login – setup")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Save & start", null)
            .setCancelable(!firstRun)
            .apply { if (!firstRun) setNegativeButton("Cancel", null) }
            .create()
        dlg.setOnDismissListener { settingsOpen = false }
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val u = user.text.toString().trim()
                val p = pass.text.toString()
                val s = secs.text.toString().toIntOrNull()
                when {
                    u.isEmpty() || p.isEmpty() -> toast("Username and password are required.")
                    s == null || s < 120 -> toast("Refresh time must be a number of seconds (120 or more).")
                    else -> {
                        cfg.username = u
                        cfg.password = p
                        cfg.portalUrl = url.text.toString().trim().ifEmpty { Config.DEFAULT_PORTAL }
                        cfg.refreshSeconds = s
                        cfg.startOnBoot = boot.isChecked
                        dlg.dismiss()
                        LoginService.send(this, LoginService.ACTION_RELOAD)
                        askBatteryExemption()
                    }
                }
            }
        }
        dlg.show()
    }

    private fun askBatteryExemption() {
        try {
            val pm = getSystemService(PowerManager::class.java)
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")))
            }
        } catch (e: Exception) { /* not available on this phone */ }
    }

    private fun showAbout() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(22), dp(18), dp(22), dp(8))
        }
        logo?.let {
            box.addView(ImageView(this).apply {
                setImageBitmap(it)
                adjustViewBounds = true
                layoutParams = LinearLayout.LayoutParams(dp(110), dp(110)).apply { bottomMargin = dp(8) }
            })
        }
        box.addView(label(20f, Color.BLACK, bold = true).apply { text = "Agnigarh Auto-Login" })
        box.addView(label(13f).apply { text = "Version 1.0" })
        box.addView(label(14f, Color.parseColor("#222222")).apply {
            gravity = Gravity.START
            setPadding(0, dp(12), 0, dp(12))
            text = ABOUT_TEXT
        })
        box.addView(label(13f).apply { text = "Developed by" })
        box.addView(label(17f, Color.BLACK, bold = true).apply { text = DEVELOPER })
        box.addView(label(14f, Color.parseColor("#222222")).apply { text = AFFILIATION })
        AlertDialog.Builder(this)
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Close", null)
            .show()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    /** Optional logo: app/src/main/assets/iitg_logo.png */
    private fun loadLogo(): Bitmap? = try {
        assets.open("iitg_logo.png").use { BitmapFactory.decodeStream(it) }
    } catch (e: Exception) {
        null
    }

    companion object {
        const val DEVELOPER = "Himangshu Kalita"
        const val AFFILIATION = "Department of Mechanical Engineering\nIndian Institute of Technology Guwahati"
        const val ABOUT_TEXT =
            "Agnigarh Auto-Login keeps you connected to the IIT Guwahati campus network.\n\n" +
            "It logs in to the Agnigarh captive portal with your saved username and password " +
            "(stored encrypted on this phone), refreshes the session before the 1200 s timeout, " +
            "shows a live countdown to the next refresh (also in the notification), and logs in " +
            "again automatically if the session drops or the Wi-Fi reconnects. It can start when " +
            "the phone starts, and has a Logout button that pauses auto-login until you log in again."
    }
}
