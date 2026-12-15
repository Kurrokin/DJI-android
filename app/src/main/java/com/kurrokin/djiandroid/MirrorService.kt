package com.kurrokin.djiandroid

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.usb.UsbManager
import android.media.MediaPlayer
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.kurrokin.djiandroid.adb.AdbConnection
import com.kurrokin.djiandroid.adb.AdbCrypto
import com.kurrokin.djiandroid.audio.AudioRouter
import com.kurrokin.djiandroid.encode.EncoderConfig
import com.kurrokin.djiandroid.encode.ScreenEncoder
import com.kurrokin.djiandroid.eyepiece.AdbStreamLink
import com.kurrokin.djiandroid.eyepiece.EyepieceLink
import com.kurrokin.djiandroid.eyepiece.EyepieceProtocol
import com.kurrokin.djiandroid.eyepiece.EyepieceSender
import com.kurrokin.djiandroid.eyepiece.TcpLink
import com.kurrokin.djiandroid.headtrack.GogglesHeadSource
import com.kurrokin.djiandroid.headtrack.HeadPose
import com.kurrokin.djiandroid.headtrack.HeadTrackingManager
import com.kurrokin.djiandroid.headtrack.ImuHeadSource
import com.kurrokin.djiandroid.headtrack.OpentrackSink
import com.kurrokin.djiandroid.headtrack.Source
import com.kurrokin.djiandroid.headtrack.airpods.AirPodsHeadSource
import com.kurrokin.djiandroid.render.PanoRenderer
import com.kurrokin.djiandroid.usb.GogglesUsb

/**
 * Foreground service that runs the whole pipeline: capture -> encode -> Eyepiece ->
 * goggles, plus the head-pose return path, head-source selection, audio routing and
 * controller intake.
 *
 * Started by [MainActivity] once the user has granted screen capture; the
 * MediaProjection result is passed in the start Intent.
 */
class MirrorService : Service() {

    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL = "mirror"
        private const val NOTIF_ID = 42
        private const val TAG = "MirrorService"

        @Volatile var status: String = "idle"
        @Volatile var statusListener: ((String) -> Unit)? = null
        private fun emitStatus(s: String) { status = s; statusListener?.invoke(s); Log.i(TAG, s) }

        @Volatile private var active: MirrorService? = null
        /** Recenter the active stream's head tracking, if one is running. */
        fun recenterActive() { active?.doRecenter() }
    }

    private fun doRecenter() {
        headManager.recenter()
        sender?.recenter()
        emitStatus("recentered head tracking")
    }

    private lateinit var settings: Settings
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var encoder: ScreenEncoder? = null
    private var sender: EyepieceSender? = null
    private var link: EyepieceLink? = null
    private var adb: AdbConnection? = null
    private var renderer: PanoRenderer? = null
    private var mediaPlayer: MediaPlayer? = null
    private var opentrack: OpentrackSink? = null

    private val headManager = HeadTrackingManager()
    private val gogglesHead = GogglesHeadSource()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopEverything(); stopSelf(); return START_NOT_STICKY }
            else -> startForegroundNotification()
        }
        active = this
        settings = Settings(this)
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        else @Suppress("DEPRECATION") intent?.getParcelableExtra(EXTRA_RESULT_DATA)

        Thread({ runPipeline(resultCode, resultData) }, "pipeline").start()
        return START_NOT_STICKY
    }

    private fun runPipeline(resultCode: Int, resultData: Intent?) {
        try {
            emitStatus("audio: " + AudioRouter(this).apply(settings.audioOutput))

            val link = openLink() ?: run {
                emitStatus("could not reach the goggles — streaming not started")
                return
            }
            this.link = link

            val config = EncoderConfig(fps = settings.fps, hdr = settings.hdr)
            val sender = EyepieceSender(link)
            this.sender = sender
            wireHeadTracking(sender)

            val encoder = ScreenEncoder(config)
            this.encoder = encoder
            val surface = encoder.start(object : ScreenEncoder.Callback {
                override fun onAccessUnit(data: ByteArray, ptsUs: Long, keyframe: Boolean) =
                    sender.sendFrame(data, ptsUs, keyframe, config.codec)
                override fun onError(message: String) = emitStatus("encoder: $message")
                override fun onConfigured(actualFps: Int, hdr: Boolean, codecName: String) {
                    sender.start(config.width, config.height, actualFps, config.codec)
                    emitStatus("streaming ${config.width}x${config.height}@$actualFps ${if (hdr) "HDR/HEVC" else "SDR/H.264"} via $codecName")
                }
            }) ?: run { emitStatus("encoder failed to start"); return }

            sender.onNeedKeyframe = { encoder.requestKeyframe() }

            when (settings.mode) {
                Settings.Mode.MIRROR -> startScreenCapture(resultCode, resultData, surface, config)
                Settings.Mode.PANO_360 -> startPano(surface, config)
            }
        } catch (e: Exception) {
            emitStatus("pipeline error: ${e.message}")
            Log.e(TAG, "pipeline", e)
        }
    }

    private fun openLink(): EyepieceLink? {
        return when (settings.transport) {
            Settings.Transport.TCP -> {
                emitStatus("connecting to 127.0.0.1:${EyepieceProtocol.PORT} (external adb forward)")
                try { TcpLink() } catch (e: Exception) { emitStatus("TCP connect failed: ${e.message}"); null }
            }
            Settings.Transport.ADB -> openViaAdb()
        }
    }

    private fun openViaAdb(): EyepieceLink? {
        val usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        val gogglesUsb = GogglesUsb(this)
        val device = gogglesUsb.findDevice()
            ?: run { emitStatus("no DJI goggles on USB (is the phone the USB host / OTG?)"); return null }
        if (!usbManager.hasPermission(device)) {
            emitStatus("USB permission for the goggles not granted yet — grant it on the main screen")
            return null
        }
        if (settings.autoEnableAdb) {
            gogglesUsb.open(device)?.let { emitStatus(gogglesUsb.enableAdb(it)); Thread.sleep(4000) }
        }
        // After enable the goggles re-enumerate; re-scan for the ADB interface.
        val adbDevice = gogglesUsb.findDevice() ?: device
        val crypto = AdbCrypto.loadOrCreate(filesDir)
        val connection = AdbConnection.open(usbManager, adbDevice, crypto) ?: run {
            emitStatus("no ADB interface on the goggles — enable ADB (root) first; see the docs")
            return null
        }
        this.adb = connection
        connection.listener = object : AdbConnection.Listener {
            override fun onStatus(message: String) = emitStatus("adb: $message")
            override fun onAuthPrompt() = emitStatus("accept the 'Allow USB debugging' prompt on the goggles")
            override fun onConnected() = emitStatus("adb connected")
            override fun onClosed(reason: String) = emitStatus("adb closed: $reason")
        }
        if (!connection.connect()) { emitStatus("ADB handshake failed / not authorised"); return null }
        return try {
            AdbStreamLink(connection.openStream("tcp:${EyepieceProtocol.PORT}"))
        } catch (e: Exception) {
            emitStatus("could not open tcp:${EyepieceProtocol.PORT} on the goggles — is Eyepiece running? ${e.message}")
            null
        }
    }

    private fun wireHeadTracking(sender: EyepieceSender) {
        opentrack = OpentrackSink()
        headManager.onPose = { pose: HeadPose ->
            renderer?.setPose(pose.yaw, pose.pitch, pose.roll)
            opentrack?.send(pose)
        }
        // Goggles POSE always feeds the goggles head source.
        sender.onPose = { p ->
            gogglesHead.submit(p.yaw, p.pitch, p.roll)
        }
        sender.onLog = { emitStatus(it) }

        when (settings.headSource) {
            Source.GOGGLES -> headManager.use(gogglesHead)
            Source.PHONE_IMU -> headManager.use(ImuHeadSource(this))
            Source.AIRPODS -> {
                val bt = (getSystemService(Context.BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager).adapter
                val airpods = AirPodsHeadSource(bt)
                if (airpods.isAvailable()) headManager.use(airpods)
                else { emitStatus("AirPods head tracking: ${airpods.unavailableReason()}; using phone IMU"); headManager.use(ImuHeadSource(this)) }
            }
        }
        sender.setHeadTracking(true)
    }

    private fun startScreenCapture(resultCode: Int, resultData: Intent?, surface: android.view.Surface?, config: EncoderConfig) {
        if (resultData == null || surface == null) { emitStatus("no screen-capture permission"); return }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mpm.getMediaProjection(resultCode, resultData)
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { emitStatus("screen capture stopped"); stopEverything() }
        }, null)
        this.projection = projection
        val metrics = resources.displayMetrics
        virtualDisplay = projection.createVirtualDisplay(
            "dji-mirror", config.width, config.height, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null
        )
        emitStatus("mirroring the phone screen to the goggles")
    }

    private fun startPano(surface: android.view.Surface?, config: EncoderConfig) {
        if (surface == null) return
        val uri = settings.pano360Uri ?: run { emitStatus("360 mode: pick a 360 video first"); return }
        val renderer = PanoRenderer(surface, config.width, config.height)
        this.renderer = renderer
        Thread({
            renderer.init()
            val player = MediaPlayer()
            mediaPlayer = player
            player.setSurface(renderer.videoSurface)
            player.setDataSource(this, Uri.parse(uri))
            player.isLooping = true
            player.setOnPreparedListener { it.start() }
            player.prepareAsync()
            emitStatus("360 playback -> goggles, steered by ${settings.headSource}")
            val frameNs = 1_000_000_000L / config.fps
            while (renderer === this.renderer) {
                renderer.drawFrame(System.nanoTime())
                Thread.sleep(frameNs / 1_000_000, (frameNs % 1_000_000).toInt())
            }
        }, "pano").start()
    }

    private fun startForegroundNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Goggles stream", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notif: Notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("DJI Android Link")
            .setContentText("Streaming to DJI Goggles 3")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun stopEverything() {
        try { sender?.stop() } catch (_: Exception) {}
        try { encoder?.release() } catch (_: Exception) {}
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        try { mediaPlayer?.release() } catch (_: Exception) {}
        try { renderer?.release() } catch (_: Exception) {}
        try { adb?.close() } catch (_: Exception) {}
        try { opentrack?.close() } catch (_: Exception) {}
        headManager.stop()
        renderer = null
        emitStatus("stopped")
    }

    override fun onDestroy() {
        stopEverything()
        if (active === this) active = null
        super.onDestroy()
    }
}
