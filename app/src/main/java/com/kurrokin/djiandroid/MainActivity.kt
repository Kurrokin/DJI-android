package com.kurrokin.djiandroid

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.AdapterView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.kurrokin.djiandroid.audio.AudioRouter
import com.kurrokin.djiandroid.controller.GamepadMapper
import com.kurrokin.djiandroid.databinding.ActivityMainBinding
import com.kurrokin.djiandroid.encode.EncoderConfig
import com.kurrokin.djiandroid.headtrack.Source
import com.kurrokin.djiandroid.usb.GogglesUsb

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var settings: Settings
    private lateinit var gogglesUsb: GogglesUsb
    private val gamepad = GamepadMapper()

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val intent = Intent(this, MirrorService::class.java).apply {
                action = MirrorService.ACTION_START
                putExtra(MirrorService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(MirrorService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, intent)
        } else {
            setStatus("screen capture permission declined")
        }
    }

    private val pick360 = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri -> if (uri != null) { settings.pano360Uri = uri.toString(); setStatus("360 video selected") } }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == GogglesUsb.ACTION_USB_PERMISSION) detectGoggles()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        settings = Settings(this)
        gogglesUsb = GogglesUsb(this)

        gamepad.onState = { s ->
            runOnUiThread {
                binding.controllerText.text =
                    "Controller: L(%.2f, %.2f) R(%.2f, %.2f) btn=%d".format(s.leftX, s.leftY, s.rightX, s.rightY, s.buttons)
            }
        }

        bindSettingsUi()
        binding.btnDetect.setOnClickListener { detectGoggles() }
        binding.btnUsbPerm.setOnClickListener { requestUsb() }
        binding.btnPick360.setOnClickListener { pick360.launch("video/*") }
        binding.btnRecenter.setOnClickListener { MirrorService.recenterActive() }
        binding.btnStart.setOnClickListener { start() }
        binding.btnStop.setOnClickListener {
            startService(Intent(this, MirrorService::class.java).apply { action = MirrorService.ACTION_STOP })
        }

        MirrorService.statusListener = { s -> runOnUiThread { binding.statusText.text = s } }
        binding.statusText.text = MirrorService.status
        requestRuntimePermissions()
    }

    override fun onResume() {
        super.onResume()
        registerReceiver(usbReceiver, IntentFilter(GogglesUsb.ACTION_USB_PERMISSION), receiverFlags())
    }

    override fun onPause() {
        super.onPause()
        try { unregisterReceiver(usbReceiver) } catch (_: Exception) {}
    }

    private fun receiverFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Context.RECEIVER_NOT_EXPORTED else 0

    private fun bindSettingsUi() {
        binding.spinnerMode.setSelection(if (settings.mode == Settings.Mode.MIRROR) 0 else 1)
        binding.spinnerFps.setSelection(if (settings.fps == 100) 0 else 1)
        binding.switchHdr.isChecked = settings.hdr
        binding.spinnerHead.setSelection(settings.headSource.ordinal)
        binding.spinnerAudio.setSelection(settings.audioOutput.ordinal)
        binding.spinnerTransport.setSelection(if (settings.transport == Settings.Transport.ADB) 0 else 1)
        binding.switchAutoAdb.isChecked = settings.autoEnableAdb

        onSelect(binding.spinnerMode) { settings.mode = if (it == 0) Settings.Mode.MIRROR else Settings.Mode.PANO_360 }
        onSelect(binding.spinnerFps) { settings.fps = if (it == 0) 100 else 60 }
        binding.switchHdr.setOnCheckedChangeListener { _, v -> settings.hdr = v; maybeWarnHdr(v) }
        onSelect(binding.spinnerHead) { settings.headSource = Source.values()[it] }
        onSelect(binding.spinnerAudio) { settings.audioOutput = AudioRouter.Output.values()[it] }
        onSelect(binding.spinnerTransport) { settings.transport = if (it == 0) Settings.Transport.ADB else Settings.Transport.TCP }
        binding.switchAutoAdb.setOnCheckedChangeListener { _, v -> settings.autoEnableAdb = v }
    }

    private fun maybeWarnHdr(on: Boolean) {
        if (on) setStatus("HDR uses HEVC Main10 — the goggles' Eyepiece receiver may only accept H.264")
    }

    private fun onSelect(spinner: android.widget.Spinner, action: (Int) -> Unit) {
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, position: Int, id: Long) = action(position)
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    private fun requestUsb() {
        val device = gogglesUsb.findDevice()
        if (device == null) { setStatus("no DJI goggles on USB — connect via OTG and make the phone the host"); return }
        if (!gogglesUsb.hasPermission(device)) gogglesUsb.requestPermission(device) else detectGoggles()
    }

    private fun detectGoggles() {
        val device: UsbDevice? = gogglesUsb.findDevice()
        if (device == null) { binding.modelText.text = "Goggles: not detected on USB"; return }
        if (!gogglesUsb.hasPermission(device)) { gogglesUsb.requestPermission(device); return }
        Thread {
            val found = gogglesUsb.open(device)
            val text = if (found == null) "Goggles: USB device found but no DUML interface"
            else when (val r = gogglesUsb.detectModel(found)) {
                is GogglesUsb.Result.Model -> "Goggles: ${r.name}" + (r.code?.let { " ($it)" } ?: "")
                is GogglesUsb.Result.Error -> "Goggles: ${r.reason}"
            }
            runOnUiThread { binding.modelText.text = text }
        }.start()
    }

    private fun start() {
        // Clamp fps display note if the encoder can't reach the requested rate.
        val cfg = EncoderConfig(fps = settings.fps, hdr = settings.hdr)
        val maxFps = com.kurrokin.djiandroid.encode.ScreenEncoder.maxFpsFor(cfg.mime, cfg.width, cfg.height)
        if (settings.fps > maxFps) setStatus("note: this device's encoder tops out near ${maxFps}fps at 1080p; it will clamp")

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        if (settings.mode == Settings.Mode.MIRROR) {
            projectionLauncher.launch(mpm.createScreenCaptureIntent())
        } else {
            // 360 mode renders our own content; no screen capture needed.
            ContextCompat.startForegroundService(this, Intent(this, MirrorService::class.java).apply {
                action = MirrorService.ACTION_START
            })
        }
    }

    private fun requestRuntimePermissions() {
        val perms = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        if (perms.isNotEmpty()) ActivityCompat.requestPermissions(this, perms.toTypedArray(), 1)
    }

    // --- gamepad / DJI-controller input (when a pad is paired to the phone) ---
    override fun onGenericMotionEvent(event: MotionEvent): Boolean =
        if (gamepad.onMotion(event)) true else super.onGenericMotionEvent(event)

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        if (gamepad.onKey(keyCode, true)) true else super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        if (gamepad.onKey(keyCode, false)) true else super.onKeyUp(keyCode, event)

    private fun setStatus(s: String) = runOnUiThread { binding.statusText.text = s }
}
