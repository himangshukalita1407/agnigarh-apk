package com.himangshu.agnigarhlogin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Shared, read-only-for-UI status published by the service. */
object State {
    // Colours first: they are used by the initialisers below.
    val GREEN = Color.parseColor("#1A7F37")
    val AMBER = Color.parseColor("#9A6700")
    val RED = Color.parseColor("#CF222E")
    val GREY = Color.parseColor("#555555")

    @Volatile var status = "Starting…"
    @Volatile var color = GREY
    @Volatile var lastRefresh = 0L
    @Volatile var lastLoginTxt = "—"
    @Volatile var history: List<String> = emptyList()
    @Volatile var paused = false
    @Volatile var needSetup = false
    @Volatile var running = false
}

/** Foreground service: keeps logging in / refreshing even when the app is closed. */
class LoginService : Service() {

    companion object {
        const val ACTION_START = "start"
        const val ACTION_REFRESH = "refresh"
        const val ACTION_LOGOUT = "logout"
        const val ACTION_LOGIN = "login"
        const val ACTION_RELOAD = "reload"          // settings changed
        const val ACTION_STOP = "stop"
        const val ACTION_STOP_LOGOUT = "stop_logout"
        private const val CHANNEL = "status"
        private const val NOTIF_ID = 1

        fun send(ctx: Context, action: String) {
            val i = Intent(ctx, LoginService::class.java).setAction(action)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }

    private lateinit var cfg: Config
    @Volatile private var portal: Portal? = null
    private val wakeQueue = LinkedBlockingQueue<Int>()
    @Volatile private var alive = true
    @Volatile private var forceRefresh = false
    @Volatile private var pendingAction: String? = null
    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val main = Handler(Looper.getMainLooper())
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        cfg = Config(this)
        portal = Portal(this, cfg)
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(CHANNEL, "Login status", NotificationManager.IMPORTANCE_LOW)
            ch.setShowBadge(false)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AgnigarhLogin:keepalive")
            .apply { setReferenceCounted(false) }
        State.running = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()
        when (intent?.action) {
            ACTION_REFRESH -> forceRefresh = true
            ACTION_LOGOUT -> pendingAction = ACTION_LOGOUT
            ACTION_STOP_LOGOUT -> pendingAction = ACTION_STOP_LOGOUT
            ACTION_LOGIN -> {
                State.paused = false
                portal?.lastRefresh = 0L
                setStatus("Logging in…", State.AMBER)
            }
            ACTION_RELOAD -> {
                State.paused = false
                portal = Portal(this, cfg)
                State.lastRefresh = 0L
            }
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        wakeQueue.offer(1)
        if (worker == null) {
            worker = Thread({ loop() }, "agnigarh-worker").also { it.start() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        alive = false
        wakeQueue.offer(1)
        wakeLock?.let { if (it.isHeld) it.release() }
        State.running = false
        State.lastRefresh = 0L
        State.status = "Stopped"
        State.color = State.GREY
        super.onDestroy()
    }

    // ------------------------------------------------------------- worker --
    private fun waitFor(ms: Long) {
        if (ms <= 0) wakeQueue.take() else wakeQueue.poll(ms, TimeUnit.MILLISECONDS)
        wakeQueue.clear()
    }

    private fun setStatus(text: String, color: Int) {
        State.status = text
        State.color = color
        State.history = (listOf("${timeFmt.format(Date())}  $text") + State.history).take(3)
        main.post { if (alive) notifyStatus() }
    }

    private fun markOk(text: String) {
        State.lastRefresh = portal?.lastRefresh ?: 0L
        State.lastLoginTxt = timeFmt.format(Date())
        setStatus(text, State.GREEN)
    }

    private fun loop() {
        var backoff = 5
        while (alive) {
            try {
                wakeLock?.acquire(10 * 60 * 1000L)      // renewed every loop
                val p = portal ?: break
                val act = pendingAction
                pendingAction = null
                if (act == ACTION_LOGOUT || act == ACTION_STOP_LOGOUT) {
                    setStatus("Logging out…", State.AMBER)
                    val ok = p.logout()
                    State.paused = true
                    State.lastRefresh = 0L
                    setStatus(if (ok) "Logged out" else "Logged out (portal didn't confirm)", State.GREY)
                    if (act == ACTION_STOP_LOGOUT) {
                        main.post { stopSelf() }
                        return
                    }
                }
                if (State.paused) {
                    waitFor(0)
                    continue
                }
                val due = System.currentTimeMillis() - p.lastRefresh >= cfg.periodMs
                if (forceRefresh && p.lastRefresh > 0) {
                    forceRefresh = false
                    setStatus("Refreshing…", State.AMBER)
                    if (p.refresh()) markOk("Connected (refreshed)")
                    else setStatus("Refresh failed – will retry", State.RED)
                } else if (p.lastRefresh == 0L || !p.online()) {
                    forceRefresh = false
                    setStatus("Logging in…", State.AMBER)
                    when (p.login()) {
                        Portal.Result.OK -> {
                            markOk("Connected")
                            backoff = 5
                        }
                        Portal.Result.ALREADY -> {
                            markOk("Connected (already logged in)")
                            backoff = 5
                        }
                        Portal.Result.BADCREDS -> {
                            setStatus("Wrong username/password", State.RED)
                            State.needSetup = true
                            waitFor(0)                  // until settings are saved
                            continue
                        }
                        Portal.Result.NOWIFI -> {
                            setStatus("Not on Wi-Fi – waiting", State.RED)
                            waitFor(backoff * 1000L)
                            backoff = minOf(backoff * 2, 120)
                            continue
                        }
                        Portal.Result.ERROR -> {
                            setStatus("Portal not reachable (${p.lastError}) – retry in ${backoff}s", State.RED)
                            waitFor(backoff * 1000L)
                            backoff = minOf(backoff * 2, 120)
                            continue
                        }
                    }
                } else if (due) {
                    setStatus("Refreshing…", State.AMBER)
                    if (p.refresh()) markOk("Connected (refreshed)")
                    else setStatus("Refresh failed – will retry", State.RED)
                }
            } catch (e: Exception) {
                setStatus("Error: ${e.message}", State.RED)
            }
            waitFor(cfg.checkEvery * 1000L)
        }
    }

    // ------------------------------------------------------- notification --
    private fun startForegroundCompat() {
        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun notifyStatus() {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
    }

    private fun servicePi(action: String, req: Int): PendingIntent {
        val i = Intent(this, LoginService::class.java).setAction(action)
        val f = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        return if (Build.VERSION.SDK_INT >= 26) PendingIntent.getForegroundService(this, req, i, f)
        else PendingIntent.getService(this, req, i, f)
    }

    private fun buildNotification(): Notification {
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        b.setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Agnigarh: ${State.status}")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
        val last = State.lastRefresh
        if (last > 0 && !State.paused) {
            // Live countdown drawn by the system, no per-second updates needed.
            b.setWhen(last + cfg.periodMs).setShowWhen(true).setUsesChronometer(true)
            if (Build.VERSION.SDK_INT >= 24) b.setChronometerCountDown(true)
            b.setContentText("Next refresh countdown")
        } else {
            b.setShowWhen(false)
            b.setContentText(if (State.paused) "Auto-login paused" else "Working…")
        }
        b.addAction(Notification.Action.Builder(null as Icon?, "Refresh", servicePi(ACTION_REFRESH, 1)).build())
        if (State.paused) {
            b.addAction(Notification.Action.Builder(null as Icon?, "Login", servicePi(ACTION_LOGIN, 2)).build())
        } else {
            b.addAction(Notification.Action.Builder(null as Icon?, "Logout", servicePi(ACTION_LOGOUT, 3)).build())
        }
        return b.build()
    }
}
