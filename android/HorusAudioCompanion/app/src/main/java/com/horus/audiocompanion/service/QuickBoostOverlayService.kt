package com.horus.audiocompanion.service

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.horus.audiocompanion.MainActivity
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.MaxBoostController
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Optional floating Quick Boost overlay (TYPE_APPLICATION_OVERLAY).
 * Disabled by default; started ONLY after explicit user opt-in and Settings.canDrawOverlays().
 */
@AndroidEntryPoint
class QuickBoostOverlayService : Service() {
    @Inject
    lateinit var maxBoostController: MaxBoostController

    private var windowManager: WindowManager? = null
    private var rootView: View? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (rootView == null) {
            attachOverlay()
        }
        return START_NOT_STICKY
    }

    private fun attachOverlay() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 180
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 22, 28, 22)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EE16181D"))
                cornerRadius = 32f
                setStroke(2, Color.parseColor("#FFD4AF37"))
            }
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleView = TextView(this).apply {
            text = getString(R.string.quickboost_title)
            setTextColor(Color.parseColor("#FFD4AF37"))
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = Button(this).apply {
            text = "×"
            setOnClickListener {
                maxBoostController.setOverlayEnabled(false)
                stopSelf()
            }
        }
        headerRow.addView(titleView)
        headerRow.addView(closeBtn)

        val boostLabel = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
        }
        val boostSeek = SeekBar(this).apply {
            max = 100
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        maxBoostController.setVolumeBoostEnabled(progress > 0)
                        maxBoostController.setVolumeBoostPercent(progress)
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }

        val sysLabel = TextView(this).apply {
            setTextColor(Color.LTGRAY)
            textSize = 13f
        }
        val sysSeek = SeekBar(this).apply {
            max = 100
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) maxBoostController.setSystemSoundPercent(progress)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }

        val openAppBtn = Button(this).apply {
            text = getString(R.string.open_full_horus_app)
            setOnClickListener {
                val launch = Intent(this@QuickBoostOverlayService, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(launch)
            }
        }

        container.addView(headerRow)
        container.addView(boostLabel)
        container.addView(boostSeek)
        container.addView(sysLabel)
        container.addView(sysSeek)
        container.addView(openAppBtn)

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        titleView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (event.rawX - touchX).toInt()
                    params.y = startY + (event.rawY - touchY).toInt()
                    runCatching { wm.updateViewLayout(container, params) }
                    true
                }
                else -> false
            }
        }

        rootView = container
        wm.addView(container, params)

        stateJob = serviceScope.launch {
            maxBoostController.state.collect { s ->
                boostLabel.text = "${getString(R.string.volume_boost_label)}: ${s.volumeBoostPercent}%"
                if (boostSeek.progress != s.volumeBoostPercent) boostSeek.progress = s.volumeBoostPercent
                sysLabel.text = "${getString(R.string.system_sound_label)}: ${s.systemSoundPercent}%"
                if (sysSeek.progress != s.systemSoundPercent) sysSeek.progress = s.systemSoundPercent
            }
        }
    }

    override fun onDestroy() {
        stateJob?.cancel()
        rootView?.let { v ->
            runCatching { windowManager?.removeView(v) }
        }
        rootView = null
        serviceScope.cancel()
        super.onDestroy()
    }
}
