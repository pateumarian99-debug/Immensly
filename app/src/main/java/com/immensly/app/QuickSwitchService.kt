package com.immensly.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlin.math.abs

/**
 * A small floating "bubble" overlay (requires [android.provider.Settings.canDrawOverlays])
 * that lists every installed clone this app has created - detected by the `.clone<id>`
 * package-name suffix [CloneViewModel.cloneApp] always appends - so the user can jump
 * straight to any of them from on top of whatever app they're currently in, without
 * returning to the home screen launcher.
 *
 * Runs as a foreground service (required to reliably keep a window alive once the host
 * Activity isn't in the foreground) with a persistent, minimum-importance notification
 * that has its own "Stop" action, so the overlay is never silently running without the
 * user being able to see and turn it off.
 */
class QuickSwitchService : Service() {

    companion object {
        private const val NOTIFICATION_CHANNEL_ID = "immensly_quick_switch"
        private const val NOTIFICATION_ID = 42
        private const val ACTION_STOP = "com.immensly.app.action.STOP_QUICK_SWITCH"
        const val ACTION_STOPPED_BROADCAST = "com.immensly.app.QUICK_SWITCH_STOPPED"

        /** Matches the `${sourcePackage}.clone${8-hex-chars}` suffix [CloneViewModel.cloneApp] appends. */
        private val CLONE_PACKAGE_SUFFIX = Regex("\\.clone[0-9a-f]{8}$")
    }

    private lateinit var windowManager: WindowManager
    private var bubbleView: View? = null
    private var listView: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        startForeground(NOTIFICATION_ID, buildNotification())
        addBubble()
    }

    override fun onDestroy() {
        super.onDestroy()
        removeOverlay(listView)
        removeOverlay(bubbleView)
        sendBroadcast(Intent(ACTION_STOPPED_BROADCAST).setPackage(packageName))
    }

    private fun buildNotification(): android.app.Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(NOTIFICATION_CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(NOTIFICATION_CHANNEL_ID, "Quick switch bar", NotificationManager.IMPORTANCE_MIN),
            )
        }
        val stopIntent = PendingIntent.getService(
            this, 0,
            Intent(this, QuickSwitchService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .setContentTitle("Quick switch bar is running")
            .setContentText("Tap the floating bubble to jump to any of your clones.")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    private fun addBubble() {
        val size = (48 * resources.displayMetrics.density).toInt()
        val bubble = TextView(this).apply {
            text = "\u21C6" // ⇆ switch glyph
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#CC6200EE"))
            }
        }
        val params = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = resources.displayMetrics.heightPixels / 3
        }
        bubbleParams = params

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        bubble.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (abs(dx) > 8 || abs(dy) > 8) moved = true
                    params.x = startX + dx
                    params.y = startY + dy
                    runCatching { windowManager.updateViewLayout(view, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) toggleCloneList()
                    true
                }
                else -> false
            }
        }

        windowManager.addView(bubble, params)
        bubbleView = bubble
    }

    private fun toggleCloneList() {
        val existing = listView
        if (existing != null) {
            removeOverlay(existing)
            listView = null
            return
        }

        val clones = installedClones()
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F2212121"))
                cornerRadius = 16f
            }
            val pad = (8 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }

        if (clones.isEmpty()) {
            list.addView(rowText("No clones installed yet"))
        } else {
            for (clone in clones) {
                list.addView(
                    rowText(clone.label) {
                        launchClone(clone.packageName)
                        toggleCloneList()
                    },
                )
            }
        }
        list.addView(rowText("Stop quick switch bar") { stopSelf() })

        val bubbleParamsSnapshot = bubbleParams
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (bubbleParamsSnapshot?.x ?: 0) + (56 * resources.displayMetrics.density).toInt()
            y = bubbleParamsSnapshot?.y ?: 0
        }
        windowManager.addView(list, params)
        listView = list
    }

    private fun rowText(label: String, onClick: (() -> Unit)? = null): TextView = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        val padH = (12 * resources.displayMetrics.density).toInt()
        val padV = (8 * resources.displayMetrics.density).toInt()
        setPadding(padH, padV, padH, padV)
        if (onClick != null) setOnClickListener { onClick() }
    }

    private fun launchClone(packageName: String) {
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
    }

    private data class CloneEntry(val packageName: String, val label: String)

    private fun installedClones(): List<CloneEntry> {
        val pm = packageManager
        return pm.getInstalledApplications(0)
            .filter { CLONE_PACKAGE_SUFFIX.containsMatchIn(it.packageName) }
            .map { CloneEntry(it.packageName, pm.getApplicationLabel(it).toString()) }
            .sortedBy { it.label.lowercase() }
    }

    private fun removeOverlay(view: View?) {
        if (view == null) return
        runCatching { windowManager.removeView(view) }
    }
}

