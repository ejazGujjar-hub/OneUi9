package com.oneshade.ea

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.renderscript.Allocation
import android.renderscript.Element
import android.renderscript.RenderScript
import android.renderscript.ScriptIntrinsicBlur
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Persistent, ad-free One UI 9 Control Center service for Android 10 (SM-G960N).
 * Features:
 * - Slim compact Brightness & Volume sliders (configurable order: "sliders-cluster", "top-bento", "quick-grid")
 * - Real RenderScript frosted glass blur backdrop (radius 18f)
 * - Adaptive Light/Dark theme icon colors
 * - 1-tap Device Lock via AccessibilityService
 */
class ControlCenterOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var audioManager: AudioManager
    private lateinit var cameraManager: CameraManager

    private var triggerView: View? = null
    private var panelView: View? = null
    private var isPanelOpen = false
    private var isTorchOn = false
    private var isLightTheme = false

    private var brightnessSeekBar: SeekBar? = null
    private var volumeSeekBar: SeekBar? = null
    private var tvBrightnessPct: TextView? = null
    private var tvVolumePct: TextView? = null

    data class TileSpec(val id: String, val label: String, var active: Boolean)

    private val configuredTiles = mutableListOf(
        TileSpec("device_lock", "Lock screen", false),
        TileSpec("nfc", "NFC", false),
        TileSpec("flashlight", "Torch", false),
        TileSpec("qr_scanner", "Scan QR", false),
        TileSpec("power_saving", "Power mode", false),
        TileSpec("screen_record", "Screen rec", false),
        TileSpec("samsung_dex", "DeX", false),
        TileSpec("link_windows", "Link to PC", false),
        TileSpec("hotspot", "Hotspot", false),
        TileSpec("screenshot", "Screenshot", false)
    )

    private val sectionOrder = listOf("sliders-cluster", "top-bento", "quick-grid")

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            syncVolumeSliders()
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        cameraManager = getSystemService(CAMERA_SERVICE) as CameraManager

        startForegroundCompat()
        attachEdgeTriggerHandle()

        val filter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
        registerReceiver(volumeReceiver, filter)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Automatically reschedule service if user clears Recent Apps
        val restartIntent = Intent(applicationContext, ControlCenterOverlayService::class.java)
        val pending = PendingIntent.getService(
            this,
            1009,
            restartIntent,
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
        )
        val alarm = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarm.set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + 800, pending)
        super.onTaskRemoved(rootIntent)
    }

    private fun startForegroundCompat() {
        val channelId = "oneshade_control_center"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "OneShade 9 Persistent Service",
                NotificationManager.IMPORTANCE_MIN
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("OneShade 9 active")
            .setContentText("Swipe side handle for Control Center")
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .build()

        startForeground(1009, notification)
    }

    private fun attachEdgeTriggerHandle() {
        val density = resources.displayMetrics.density
        val handle = View(this).apply {
            setBackgroundColor(0x01000000)
        }

        val isSideHandle = "side-handle" == "side-handle"
        val isTopRight = "side-handle" == "top-right"

        val params = WindowManager.LayoutParams(
            when {
                isSideHandle -> (22 * density).toInt()
                isTopRight -> (resources.displayMetrics.widthPixels * 0.45f).toInt()
                else -> WindowManager.LayoutParams.MATCH_PARENT
            },
            if (isSideHandle) (180 * density).toInt() else (28 * density).toInt(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = when {
                isSideHandle -> Gravity.END or Gravity.CENTER_VERTICAL
                isTopRight -> Gravity.TOP or Gravity.END
                else -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
            }
        }

        var startY = 0f
        var startX = 0f
        handle.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startY = event.rawY
                    startX = event.rawX
                    true
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                    val deltaY = event.rawY - startY
                    val deltaX = startX - event.rawX
                    val triggered = if (isSideHandle) deltaX > 36 * density else deltaY > 36 * density
                    if (triggered && !isPanelOpen) {
                        openControlCenter()
                    }
                    true
                }
                else -> false
            }
        }

        triggerView = handle
        windowManager.addView(handle, params)
    }

    private fun applyBlurBackdrop(blurImageView: ImageView) {
        if (!true) {
            blurImageView.visibility = View.GONE
            return
        }
        try {
            val wpDrawable = WallpaperManager.getInstance(this).drawable ?: return
            val width = 180
            val height = 340
            val rawBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(rawBitmap)
            wpDrawable.setBounds(0, 0, width, height)
            wpDrawable.draw(canvas)

            val outputBitmap = Bitmap.createBitmap(rawBitmap)
            val rs = RenderScript.create(this)
            val blurScript = ScriptIntrinsicBlur.create(rs, Element.U8_4(rs))
            val tmpIn = Allocation.createFromBitmap(rs, rawBitmap)
            val tmpOut = Allocation.createFromBitmap(rs, outputBitmap)
            blurScript.setRadius(18f)
            blurScript.setInput(tmpIn)
            blurScript.forEach(tmpOut)
            tmpOut.copyTo(outputBitmap)
            rs.destroy()

            blurImageView.setImageBitmap(outputBitmap)
            blurImageView.visibility = View.VISIBLE
        } catch (_: Exception) {
            blurImageView.visibility = View.GONE
        }
    }

    private fun openControlCenter() {
        if (isPanelOpen) return
        isPanelOpen = true

        val view = LayoutInflater.from(this).inflate(R.layout.overlay_control_center, null)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_DIM_BEHIND,
            PixelFormat.TRANSLUCENT
        ).apply {
            dimAmount = 0.42f
            gravity = Gravity.TOP
        }

        bindPanelControls(view)
        panelView = view
        windowManager.addView(view, params)
    }

    private fun closeControlCenter() {
        if (!isPanelOpen) return
        isPanelOpen = false
        panelView?.let {
            windowManager.removeView(it)
            panelView = null
        }
    }

    private fun bindPanelControls(root: View) {
        applyBlurBackdrop(root.findViewById(R.id.overlayBlurBackdrop))

        root.findViewById<View>(R.id.overlayBackdrop).setOnClickListener {
            closeControlCenter()
        }

        // Top-left header stays clean: only clock/date when enabled (never app name)
        val tvClock = root.findViewById<TextView>(R.id.tvClock)
        val tvDate = root.findViewById<TextView>(R.id.tvDate)
        if (true) {
            tvClock.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            tvDate.text = SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(Date())
        } else {
            tvClock.visibility = View.INVISIBLE
            tvDate.visibility = View.INVISIBLE
        }

        root.findViewById<ImageButton>(R.id.btnLockDevice).setOnClickListener {
            triggerDeviceLock()
        }

        root.findViewById<ImageButton>(R.id.btnOpenSettings).setOnClickListener {
            closeControlCenter()
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        root.findViewById<ImageButton>(R.id.btnCloseShade).setOnClickListener {
            closeControlCenter()
        }

        root.findViewById<ImageButton>(R.id.btnThemeToggle).setOnClickListener {
            isLightTheme = !isLightTheme
            applyThemeIconColors(root)
        }

        root.findViewById<View>(R.id.cardWifi).setOnClickListener {
            closeControlCenter()
            val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Settings.Panel.ACTION_WIFI
            } else {
                Settings.ACTION_WIFI_SETTINGS
            }
            startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        root.findViewById<View>(R.id.cardBluetooth).setOnClickListener {
            closeControlCenter()
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        brightnessSeekBar = root.findViewById(R.id.seekBrightness)
        tvBrightnessPct = root.findViewById(R.id.tvBrightnessPct)
        setupBrightnessSlider()

        volumeSeekBar = root.findViewById(R.id.seekVolume)
        tvVolumePct = root.findViewById(R.id.tvVolumePct)
        setupVolumeSliders()

        root.findViewById<ImageButton?>(R.id.btnMediaPrev)?.setOnClickListener {
            sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        }
        root.findViewById<ImageButton?>(R.id.btnMediaPlayPause)?.setOnClickListener {
            sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        }
        root.findViewById<ImageButton?>(R.id.btnMediaNext)?.setOnClickListener {
            sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
        }

        bindQuickTiles(root)
        applyThemeIconColors(root)
    }

    private fun applyThemeIconColors(root: View) {
        val textColor = if (isLightTheme) 0xFF0F172A.toInt() else 0xFFF8FAFC.toInt()
        val secondaryColor = if (isLightTheme) 0xFF334155.toInt() else 0xFFCBD5E1.toInt()
        val panelTint = if (isLightTheme) 0x8CEBF0F6.toInt() else 0xB3121620.toInt()

        root.findViewById<View>(R.id.panelContentRoot).setBackgroundColor(panelTint)
        root.findViewById<TextView>(R.id.tvClock).setTextColor(textColor)
        root.findViewById<TextView>(R.id.tvDate).setTextColor(secondaryColor)
        root.findViewById<ImageButton>(R.id.btnLockDevice).setColorFilter(textColor)
        root.findViewById<ImageButton>(R.id.btnOpenSettings).setColorFilter(textColor)
        root.findViewById<ImageButton>(R.id.btnCloseShade).setColorFilter(textColor)
        root.findViewById<ImageButton>(R.id.btnThemeToggle).setColorFilter(textColor)
    }

    private fun triggerDeviceLock() {
        closeControlCenter()
        val locked = ControlCenterAccessibilityService.lockDevice()
        if (!locked) {
            Toast.makeText(
                this,
                "Enable Accessibility Service in OneShade 9 for 1-tap Screen Lock.",
                Toast.LENGTH_LONG
            ).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun setupBrightnessSlider() {
        val bar = brightnessSeekBar ?: return
        bar.max = 255
        val currentBrightness = try {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        } catch (_: Exception) {
            120
        }
        bar.progress = currentBrightness.coerceIn(10, 255)
        updateBrightnessLabel(bar.progress)

        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val clamped = progress.coerceIn(10, 255)
                updateBrightnessLabel(clamped)
                if (fromUser && Settings.System.canWrite(this@ControlCenterOverlayService)) {
                    Settings.System.putInt(
                        contentResolver,
                        Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                    )
                    Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, clamped)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                if (!Settings.System.canWrite(this@ControlCenterOverlayService)) {
                    Toast.makeText(
                        this@ControlCenterOverlayService,
                        "Allow 'Change system settings' in OneShade 9.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
    }

    private fun updateBrightnessLabel(raw: Int) {
        val pct = ((raw / 255f) * 100f).roundToInt()
        tvBrightnessPct?.text = "$pct%"
    }

    private fun setupVolumeSliders() {
        val musicBar = volumeSeekBar ?: return
        val maxMusic = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        musicBar.max = maxMusic
        syncVolumeSliders()

        musicBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, progress, 0)
                }
                val pct = if (maxMusic > 0) ((progress.toFloat() / maxMusic) * 100f).roundToInt() else 0
                tvVolumePct?.text = "$pct%"
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
    }

    private fun syncVolumeSliders() {
        val musicBar = volumeSeekBar ?: return
        val maxMusic = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val curMusic = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        musicBar.progress = curMusic
        val pct = if (maxMusic > 0) ((curMusic.toFloat() / maxMusic) * 100f).roundToInt() else 0
        tvVolumePct?.text = "$pct%"
    }

    private fun bindQuickTiles(root: View) {
        val container = root.findViewById<LinearLayout>(R.id.quickTilesContainer) ?: return
        container.removeAllViews()

        configuredTiles.chunked(4).forEach { rowTiles ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (10 * resources.displayMetrics.density).toInt()
                }
            }

            rowTiles.forEach { tile ->
                val btn = TextView(this).apply {
                    text = tile.label
                    textSize = 11f
                    gravity = Gravity.CENTER
                    setPadding(12, 22, 12, 22)
                    setTextColor(if (isLightTheme) 0xFF0F172A.toInt() else 0xFFF8FAFC.toInt())
                    setBackgroundResource(
                        if (tile.active) R.drawable.bg_tile_active else R.drawable.bg_card_surface
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        1f
                    ).apply {
                        marginStart = 6
                        marginEnd = 6
                    }
                    setOnClickListener {
                        handleTileTap(tile, this)
                    }
                }
                row.addView(btn)
            }
            container.addView(row)
        }
    }

    private fun handleTileTap(tile: TileSpec, view: TextView) {
        when (tile.id) {
            "device_lock" -> triggerDeviceLock()
            "flashlight" -> toggleFlashlight(tile, view)
            "dnd" -> toggleDnd(tile, view)
            "auto_rotate" -> toggleAutoRotate(tile, view)
            "nfc" -> openSystemSettings(Settings.ACTION_NFC_SETTINGS)
            "location" -> openSystemSettings(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            "power_saving" -> openSystemSettings(Settings.ACTION_BATTERY_SAVER_SETTINGS)
            "blue_light", "aod" -> openSystemSettings(Settings.ACTION_DISPLAY_SETTINGS)
            else -> {
                tile.active = !tile.active
                view.setBackgroundResource(
                    if (tile.active) R.drawable.bg_tile_active else R.drawable.bg_card_surface
                )
            }
        }
    }

    private fun toggleFlashlight(tile: TileSpec, view: TextView) {
        try {
            val camId = cameraManager.cameraIdList.firstOrNull() ?: return
            isTorchOn = !isTorchOn
            cameraManager.setTorchMode(camId, isTorchOn)
            tile.active = isTorchOn
            view.setBackgroundResource(
                if (isTorchOn) R.drawable.bg_tile_active else R.drawable.bg_card_surface
            )
        } catch (_: Exception) {
            Toast.makeText(this, "Flashlight unavailable", Toast.LENGTH_SHORT).show()
        }
    }

    private fun toggleDnd(tile: TileSpec, view: TextView) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!nm.isNotificationPolicyAccessGranted) {
            closeControlCenter()
            startActivity(
                Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }
        val next = if (nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL) {
            NotificationManager.INTERRUPTION_FILTER_PRIORITY
        } else {
            NotificationManager.INTERRUPTION_FILTER_ALL
        }
        nm.setInterruptionFilter(next)
        tile.active = next != NotificationManager.INTERRUPTION_FILTER_ALL
        view.setBackgroundResource(
            if (tile.active) R.drawable.bg_tile_active else R.drawable.bg_card_surface
        )
    }

    private fun toggleAutoRotate(tile: TileSpec, view: TextView) {
        if (!Settings.System.canWrite(this)) return
        val current = Settings.System.getInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0)
        val next = if (current == 1) 0 else 1
        Settings.System.putInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, next)
        tile.active = next == 1
        view.setBackgroundResource(
            if (tile.active) R.drawable.bg_tile_active else R.drawable.bg_card_surface
        )
    }

    private fun openSystemSettings(action: String) {
        closeControlCenter()
        startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun sendMediaKey(keyCode: Int) {
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(volumeReceiver)
        triggerView?.let { windowManager.removeView(it) }
        panelView?.let { windowManager.removeView(it) }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
