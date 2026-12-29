package dev.gyrovr

import android.app.Activity
import android.hardware.display.DisplayManager
import android.app.AlertDialog
import android.content.Intent
import android.content.ComponentName
import android.content.ServiceConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import android.content.pm.PackageManager
import android.view.InputDevice
import android.view.Display
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import rikka.shizuku.Shizuku

/** Launcher screen: controller check, motion settings, and mode selection. */
class MainActivity : Activity() {
    private val imu = ControllerImu(Fusion())
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("gyrovr", MODE_PRIVATE) }
    private lateinit var status: TextView
    private var name: String? = null
    private var ticks = 0
    private var shellService: IGyroShellService? = null
    private lateinit var shizukuStatus: TextView
    private val shellArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(packageName, GyroShellService::class.java.name))
            .processNameSuffix("gyrovr_shell").debuggable(BuildConfig.DEBUG).version(2)
    }
    private val shellConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            shellService = IGyroShellService.Stub.asInterface(binder)
            val result = runCatching { shellService?.ping() ?: "Connected, but no response" }
                .getOrElse { "Bridge error: ${it.message}" }
            runOnUiThread { shizukuStatus.text = result }
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            shellService = null
            runOnUiThread { shizukuStatus.text = "Shizuku service disconnected" }
        }
    }
    private val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == SHIZUKU_REQUEST && grantResult == PackageManager.PERMISSION_GRANTED) {
            connectShizukuService()
        } else if (requestCode == SHIZUKU_REQUEST) {
            shizukuStatus.text = "Shizuku permission denied. Tap Connect to try again."
        }
    }

    private val refresh = object : Runnable {
        override fun run() {
            if (name == null && ticks++ % 10 == 0) name = startController()
            status.text = if (name == null) {
                "No controller motion sensors found.\n\nPair the DS4 in Bluetooth settings (hold SHARE + PS).\n" +
                    "${Build.MODEL}, Android ${Build.VERSION.RELEASE}"
            } else {
                "$name (device ${imu.selectedDeviceId})\ngyro  %.2f  %.2f  %.2f rad/s\naccel %.2f  %.2f  %.2f m/s²\nsamples ${imu.samples}".format(
                    imu.gyro[0], imu.gyro[1], imu.gyro[2], imu.accel[0], imu.accel[1], imu.accel[2])
            }
            handler.postDelayed(this, 200)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        Shizuku.addRequestPermissionResultListener(permissionListener)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 72, 48, 48)
        }
        column.addView(TextView(this).apply { text = "GYROVR"; textSize = 28f })
        column.addView(TextView(this).apply { text = "Controller-powered VR experiments"; textSize = 14f })
        status = TextView(this).apply { textSize = 16f; setPadding(0, 28, 0, 20) }
        column.addView(status)
        shizukuStatus = TextView(this).apply {
            textSize = 14f
            text = "Shizuku: not connected"
            setPadding(0, 8, 0, 8)
        }
        column.addView(shizukuStatus)
        button(column, "Connect Shizuku (virtual display bridge)") { connectShizuku() }
        button(column, "Launch game on secondary display") { showGameLauncher() }
        button(column, "VR Game Mode (V0.7)") { showGameModeLauncher() }
        button(column, "Controller & gyro settings") { showSettings() }
        button(column, "Virtual Cinema: test screen") { open(false, null) }
        button(column, "Virtual Cinema: play a video") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("video/*"), 1)
        }
        button(column, "VR demo (head tracking)") { open(true, null) }
        button(column, "Spatial Desktop (V0.6)") { showSpatialLauncher() }
        setContentView(ScrollView(this).apply { addView(column) })
    }

    private fun startController(): String? = imu.start(
        prefs.getInt("device_id", -1).takeIf { it >= 0 },
        prefs.getInt("sensitivity", 100) / 100f,
        prefs.getBoolean("invert_x", false), prefs.getBoolean("invert_y", false), prefs.getBoolean("invert_z", false)
    )

    private fun showSettings() {
        val devices = ControllerImu.supportedDevices()
        val labels = listOf("Auto-detect controller") + devices.map { "${it.name} (ID ${it.id})" }
        val selectedId = prefs.getInt("device_id", -1)
        val selectedIndex = if (selectedId < 0) 0 else (devices.indexOfFirst { it.id == selectedId } + 1).coerceAtLeast(0)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 24, 40, 8)
        }
        root.addView(TextView(this).apply { text = "Motion controller"; textSize = 16f })
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, labels)
            setSelection(selectedIndex.coerceAtMost(labels.lastIndex))
        }
        root.addView(spinner)
        val sensitivityLabel = TextView(this).apply { textSize = 15f }
        root.addView(sensitivityLabel)
        val sensitivity = SeekBar(this).apply {
            max = 275
            progress = (prefs.getInt("sensitivity", 100) - 25).coerceIn(0, 275)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    sensitivityLabel.text = "Gyro sensitivity: ${"%.2f".format((value + 25) / 100f)}x"
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }
        sensitivityLabel.text = "Gyro sensitivity: ${"%.2f".format((sensitivity.progress + 25) / 100f)}x"
        root.addView(sensitivity)
        val invertX = CheckBox(this).apply { text = "Invert X axis"; isChecked = prefs.getBoolean("invert_x", false) }
        val invertY = CheckBox(this).apply { text = "Invert Y axis"; isChecked = prefs.getBoolean("invert_y", false) }
        val invertZ = CheckBox(this).apply { text = "Invert Z axis"; isChecked = prefs.getBoolean("invert_z", false) }
        root.addView(invertX); root.addView(invertY); root.addView(invertZ)
        root.addView(TextView(this).apply {
            text = "Tip: Keep the controller fixed to the headset. Use OPTIONS in VR to recenter."
            textSize = 13f
        })
        AlertDialog.Builder(this).setTitle("Controller settings").setView(root)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Reset", null)
            .setPositiveButton("Save") { _, _ ->
                val chosen = spinner.selectedItemPosition
                prefs.edit()
                    .putInt("device_id", if (chosen == 0) -1 else devices[chosen - 1].id)
                    .putInt("sensitivity", sensitivity.progress + 25)
                    .putBoolean("invert_x", invertX.isChecked)
                    .putBoolean("invert_y", invertY.isChecked)
                    .putBoolean("invert_z", invertZ.isChecked).apply()
                name = null; ticks = 0; imu.stop()
            }.create().also { dialog ->
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                        sensitivity.progress = 75
                        invertX.isChecked = false; invertY.isChecked = false; invertZ.isChecked = false
                        spinner.setSelection(0)
                    }
                }
            }.show()
    }

    private fun button(parent: LinearLayout, label: String, action: () -> Unit) {
        parent.addView(Button(this).apply { text = label; setOnClickListener { action() } })
    }

    private fun open(vr: Boolean, video: Uri?) {
        startActivity(Intent(this, VrActivity::class.java).putExtra("vr", vr).setData(video))
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        val uri = data?.data
        if (result == RESULT_OK && uri != null) open(false, uri)
    }


    private data class LaunchableApp(val label: String, val packageName: String) {
        override fun toString() = "$label ($packageName)"
    }

    private data class DisplayChoice(val id: Int, val label: String) {
        override fun toString() = label
    }

    @Suppress("DEPRECATION")
    private fun showGameLauncher() {
        val bridge = shellService
        if (bridge == null) {
            AlertDialog.Builder(this).setTitle("Shizuku not connected")
                .setMessage("Connect Shizuku first, then grant GyroVR permission.")
                .setPositiveButton("OK", null).show()
            return
        }

        val pm = packageManager
        val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            .mapNotNull { info ->
                if (pm.getLaunchIntentForPackage(info.packageName) == null) return@mapNotNull null
                if (info.packageName == packageName) return@mapNotNull null
                LaunchableApp(pm.getApplicationLabel(info).toString(), info.packageName)
            }
            .sortedBy { it.label.lowercase() }

        val dm = getSystemService(DISPLAY_SERVICE) as DisplayManager
        val displays = dm.displays.map { d ->
            DisplayChoice(d.displayId, "${d.name} — ID ${d.displayId} (${d.mode.physicalWidth}×${d.mode.physicalHeight})")
        }.filter { it.id != Display.DEFAULT_DISPLAY }

        if (apps.isEmpty()) {
            AlertDialog.Builder(this).setMessage("No launchable apps were found.")
                .setPositiveButton("OK", null).show()
            return
        }
        if (displays.isEmpty()) {
            AlertDialog.Builder(this).setTitle("No secondary display found")
                .setMessage("On your phone, open Settings → Additional settings → Developer options → Simulate secondary displays. Enable a small simulated display, then return here and try again.\n\nThis launcher uses a display Android has already created; it does not create the display itself yet.")
                .setPositiveButton("OK", null).show()
            return
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 20, 36, 8)
        }
        root.addView(TextView(this).apply { text = "Choose an installed app"; textSize = 14f })
        val appSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, apps)
        }
        root.addView(appSpinner)
        root.addView(TextView(this).apply { text = "Choose a secondary display"; textSize = 14f; setPadding(0, 16, 0, 0) })
        val displaySpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, displays)
        }
        root.addView(displaySpinner)
        AlertDialog.Builder(this).setTitle("Game display launcher").setView(root)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Launch") { _, _ ->
                val app = apps[appSpinner.selectedItemPosition]
                val display = displays[displaySpinner.selectedItemPosition]
                shizukuStatus.text = "Launching ${app.label} on display ${display.id}…"
                Thread {
                    val result = runCatching { bridge.launchApp(app.packageName, display.id) }
                        .getOrElse { "Launch error: ${it.message}" }
                    runOnUiThread { shizukuStatus.text = result }
                }.start()
            }.show()
    }


    private fun showGameModeLauncher() = showVrAppLauncher(gameMode = true)

    @Suppress("DEPRECATION")
    private fun showSpatialLauncher() = showVrAppLauncher(gameMode = false)

    @Suppress("DEPRECATION")
    private fun showVrAppLauncher(gameMode: Boolean) {
        val bridge = shellService
        if (bridge == null) {
            AlertDialog.Builder(this).setTitle("Shizuku not connected")
                .setMessage("Connect Shizuku and grant GyroVR permission first.")
                .setPositiveButton("OK", null).show()
            return
        }
        val pm = packageManager
        val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            .mapNotNull { info ->
                if (info.packageName == packageName || pm.getLaunchIntentForPackage(info.packageName) == null) null
                else LaunchableApp(pm.getApplicationLabel(info).toString(), info.packageName)
            }.sortedBy { it.label.lowercase() }
        val dm = getSystemService(DISPLAY_SERVICE) as DisplayManager
        val displays = dm.displays.filter { it.displayId != Display.DEFAULT_DISPLAY }
            .map { DisplayChoice(it.displayId, "${it.name} — ID ${it.displayId} (${it.mode.physicalWidth}×${it.mode.physicalHeight})") }
        if (apps.isEmpty() || displays.isEmpty()) {
            AlertDialog.Builder(this).setTitle("Setup needed")
                .setMessage(if (displays.isEmpty()) "Create a simulated secondary display in Developer Options first." else "No launchable apps found.")
                .setPositiveButton("OK", null).show()
            return
        }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(36, 20, 36, 8) }
        root.addView(TextView(this).apply { text = "App to show in VR"; textSize = 14f })
        val appSpinner = Spinner(this).apply { adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, apps) }
        root.addView(appSpinner)
        root.addView(TextView(this).apply { text = "Secondary display"; textSize = 14f; setPadding(0, 16, 0, 0) })
        val displaySpinner = Spinner(this).apply { adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, displays) }
        root.addView(displaySpinner)
        AlertDialog.Builder(this).setTitle(if (gameMode) "Start VR Game Mode" else "Start VR desktop").setView(root)
            .setNegativeButton("Cancel", null)
            .setPositiveButton(if (gameMode) "Play in VR" else "Launch in VR") { _, _ ->
                val app = apps[appSpinner.selectedItemPosition]
                val display = displays[displaySpinner.selectedItemPosition]
                shizukuStatus.text = "Launching ${app.label} on display ${display.id}…"
                Thread {
                    val result = runCatching { bridge.launchApp(app.packageName, display.id) }
                        .getOrElse { "Launch error: ${it.message}" }
                    runOnUiThread {
                        shizukuStatus.text = result
                        startActivity(Intent(this, VrActivity::class.java)
                            .putExtra("vr", true).putExtra("spatial", !gameMode)
                            .putExtra("game_mode", gameMode)
                            .putExtra("display_id", display.id).putExtra("app_label", app.label))
                    }
                }.start()
            }.show()
    }

    private fun connectShizuku() {
        if (!Shizuku.pingBinder()) {
            shizukuStatus.text = "Shizuku binder not found. Open Shizuku and start its service."
            return
        }
        try {
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                connectShizukuService()
            } else {
                Shizuku.requestPermission(SHIZUKU_REQUEST)
                shizukuStatus.text = "Waiting for Shizuku permission…"
            }
        } catch (e: Exception) {
            shizukuStatus.text = "Shizuku error: ${e.message}"
        }
    }

    private fun connectShizukuService() {
        try {
            Shizuku.bindUserService(shellArgs, shellConnection)
            shizukuStatus.text = "Connecting to Shizuku shell service…"
        } catch (e: Exception) {
            shizukuStatus.text = "Could not bind Shizuku service: ${e.message}"
        }
    }

    override fun onResume() { super.onResume(); name = null; ticks = 0; handler.post(refresh) }
    override fun onPause() { handler.removeCallbacks(refresh); imu.stop(); super.onPause() }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permissionListener)
        if (shellService != null) {
            runCatching { Shizuku.unbindUserService(shellArgs, shellConnection, false) }
        }
        shellService = null
        super.onDestroy()
    }

    companion object { private const val SHIZUKU_REQUEST = 4201 }
}
