package dev.gyrovr

import android.app.Activity
import android.content.ComponentName
import android.content.ServiceConnection
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.content.pm.PackageManager
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Toast
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class VrActivity : Activity() {
    private val fusion = Fusion()
    private val imu = ControllerImu(fusion)
    private lateinit var view: GLSurfaceView
    private lateinit var renderer: StereoRenderer
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var resumed = false
    private val prefs by lazy { getSharedPreferences("gyrovr", MODE_PRIVATE) }
    private val displayId by lazy { intent.getIntExtra("display_id", -1) }
    private val captureExecutor = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var shellService: IGyroShellService? = null
    private var captureStarted = false
    private val shellArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(packageName, GyroShellService::class.java.name))
            .processNameSuffix("gyrovr_shell").debuggable(BuildConfig.DEBUG).version(2)
    }
    private val shellConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            shellService = IGyroShellService.Stub.asInterface(binder)
            if (displayId >= 0) startDisplayCapture()
        }
        override fun onServiceDisconnected(name: ComponentName?) { shellService = null }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val vr = intent.getBooleanExtra("vr", false)
        val spatial = intent.getBooleanExtra("spatial", false)
        val video = intent.data
        view = GLSurfaceView(this)
        view.setEGLContextClientVersion(2)
        view.preserveEGLContextOnPause = true
        renderer = StereoRenderer(fusion, vr, video != null, spatial, intent.getBooleanExtra("game_mode", false)) { texture ->
            runOnUiThread { if (video != null) play(video, Surface(texture)) }
        }
        renderer.lensK1 = prefs.getInt("lens_k1", 22) / 100f
        renderer.lensK2 = prefs.getInt("lens_k2", 10) / 100f
        renderer.eyeSeparation = prefs.getInt("ipd", 64) / 1000f
        renderer.screenScale = prefs.getInt("screen_scale", 100) / 100f
        view.setRenderer(renderer)
        setContentView(view)
        if (displayId >= 0) connectCaptureBridge()
    }

    private fun connectCaptureBridge() {
        if (!Shizuku.pingBinder()) {
            Toast.makeText(this, "Start Shizuku, then reopen Spatial Desktop", Toast.LENGTH_LONG).show()
            return
        }
        try {
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Grant GyroVR Shizuku permission first", Toast.LENGTH_LONG).show()
                return
            }
            Shizuku.bindUserService(shellArgs, shellConnection)
        } catch (e: Exception) {
            Toast.makeText(this, "Shizuku bridge: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun startDisplayCapture() {
        if (captureStarted) return
        captureStarted = true
        captureExecutor.scheduleWithFixedDelay({
            try {
                val bytes = shellService?.captureDisplay(displayId) ?: return@scheduleWithFixedDelay
                if (bytes.isNotEmpty()) {
                    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bitmap != null) renderer.setDisplayFrame(bitmap)
                }
            } catch (_: Exception) { }
        }, 0, 250, TimeUnit.MILLISECONDS)
    }

    private fun forwardKey(keyCode: Int) {
        val service = shellService ?: return
        val id = displayId
        if (id < 0) return
        Thread { runCatching { service.sendKeyEvent(id, keyCode) } }.start()
    }

    private fun play(uri: Uri, target: Surface) {
        if (isDestroyed) { target.release(); return }
        player?.release(); surface?.release(); surface = target
        player = MediaPlayer().apply {
            setOnVideoSizeChangedListener { _, w, h -> if (h > 0) renderer.aspect = w.toFloat() / h }
            setOnPreparedListener { if (resumed) it.start() }
            setOnErrorListener { _, what, extra ->
                Toast.makeText(this@VrActivity, "Video error $what/$extra", Toast.LENGTH_LONG).show(); true
            }
            setDataSource(this@VrActivity, uri); setSurface(target); isLooping = true; prepareAsync()
        }
    }

    override fun onKeyDown(code: Int, event: KeyEvent): Boolean {
        val spatial = intent.getBooleanExtra("spatial", false)
        val gameMode = intent.getBooleanExtra("game_mode", false)
        if (gameMode && displayId >= 0) {
            val gameKey = when (code) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B,
                KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
                KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1,
                KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2,
                KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_SELECT -> code
                KeyEvent.KEYCODE_BUTTON_THUMBL -> KeyEvent.KEYCODE_ENTER
                else -> null
            }
            if (gameKey != null) { forwardKey(gameKey); return true }
        }
        when (code) {
            KeyEvent.KEYCODE_BUTTON_START -> fusion.recenter()
            KeyEvent.KEYCODE_BUTTON_Y -> renderer.headLocked = !renderer.headLocked
            KeyEvent.KEYCODE_BUTTON_A -> if (spatial) forwardKey(KeyEvent.KEYCODE_ENTER)
                else player?.let { if (it.isPlaying) it.pause() else it.start() }
            KeyEvent.KEYCODE_BUTTON_B -> if (spatial) forwardKey(KeyEvent.KEYCODE_BACK)
                else renderer.eyeSeparation = (renderer.eyeSeparation - 0.002f).coerceAtLeast(0.04f)
            KeyEvent.KEYCODE_BUTTON_X -> if (spatial) forwardKey(KeyEvent.KEYCODE_SPACE)
                else renderer.eyeSeparation = (renderer.eyeSeparation + 0.002f).coerceAtMost(0.08f)
            KeyEvent.KEYCODE_BUTTON_L1 -> if (spatial) renderer.moveSelection(-1) else renderer.distance = (renderer.distance + 0.25f).coerceAtMost(8f)
            KeyEvent.KEYCODE_BUTTON_R1 -> if (spatial) renderer.moveSelection(1) else renderer.distance = (renderer.distance - 0.25f).coerceAtLeast(2f)
            KeyEvent.KEYCODE_BUTTON_L2 -> if (spatial) forwardKey(KeyEvent.KEYCODE_BUTTON_L2) else renderer.screenScale = (renderer.screenScale - 0.05f).coerceAtLeast(0.5f)
            KeyEvent.KEYCODE_BUTTON_R2 -> if (spatial) forwardKey(KeyEvent.KEYCODE_BUTTON_R2) else renderer.screenScale = (renderer.screenScale + 0.05f).coerceAtMost(1.8f)
            KeyEvent.KEYCODE_DPAD_LEFT -> if (spatial) forwardKey(KeyEvent.KEYCODE_DPAD_LEFT) else renderer.lensK1 = (renderer.lensK1 - 0.01f).coerceAtLeast(-0.2f)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (spatial) forwardKey(KeyEvent.KEYCODE_DPAD_RIGHT) else renderer.lensK1 = (renderer.lensK1 + 0.01f).coerceAtMost(0.6f)
            KeyEvent.KEYCODE_DPAD_DOWN -> if (spatial) forwardKey(KeyEvent.KEYCODE_DPAD_DOWN) else renderer.lensK2 = (renderer.lensK2 - 0.01f).coerceAtLeast(-0.2f)
            KeyEvent.KEYCODE_DPAD_UP -> if (spatial) forwardKey(KeyEvent.KEYCODE_DPAD_UP) else renderer.lensK2 = (renderer.lensK2 + 0.01f).coerceAtMost(0.6f)
            KeyEvent.KEYCODE_BUTTON_SELECT -> { fusion.resetCalibration(); fusion.recenter() }
            else -> return super.onKeyDown(code, event)
        }
        return true
    }

    override fun onKeyUp(code: Int, event: KeyEvent): Boolean {
        if (intent.getBooleanExtra("spatial", false) && displayId >= 0) {
            when (code) {
                KeyEvent.KEYCODE_BUTTON_L2 -> forwardKey(KeyEvent.KEYCODE_BUTTON_L2)
                KeyEvent.KEYCODE_BUTTON_R2 -> forwardKey(KeyEvent.KEYCODE_BUTTON_R2)
            }
        }
        return super.onKeyUp(code, event)
    }

    override fun onGenericMotionEvent(event: MotionEvent) = true

    private fun immersive() {
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
    override fun onWindowFocusChanged(focus: Boolean) { super.onWindowFocusChanged(focus); if (focus) immersive() }

    override fun onResume() {
        super.onResume(); resumed = true; view.onResume()
        val name = imu.start(prefs.getInt("device_id", -1).takeIf { it >= 0 },
            prefs.getInt("sensitivity", 100) / 100f, prefs.getBoolean("invert_x", false),
            prefs.getBoolean("invert_y", false), prefs.getBoolean("invert_z", false))
        if (name == null) { renderer.headLocked = true; Toast.makeText(this, "No motion sensors: head tracking off", Toast.LENGTH_LONG).show() }
    }

    override fun onPause() {
        resumed = false; imu.stop()
        prefs.edit().putInt("screen_scale", (renderer.screenScale * 100).toInt())
            .putInt("lens_k1", (renderer.lensK1 * 100).toInt()).putInt("lens_k2", (renderer.lensK2 * 100).toInt())
            .putInt("ipd", (renderer.eyeSeparation * 1000).toInt()).apply()
        player?.let { if (it.isPlaying) it.pause() }; view.onPause(); super.onPause()
    }

    override fun onDestroy() {
        captureExecutor.shutdownNow()
        player?.release(); surface?.release()
        if (shellService != null) runCatching { Shizuku.unbindUserService(shellArgs, shellConnection, false) }
        shellService = null
        super.onDestroy()
    }
}
