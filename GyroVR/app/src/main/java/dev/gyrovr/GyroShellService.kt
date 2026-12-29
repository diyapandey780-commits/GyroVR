package dev.gyrovr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.os.Process
import java.io.ByteArrayOutputStream

/** Runs with Shizuku shell identity. Provides app launch, display snapshots and input forwarding. */
class GyroShellService : IGyroShellService.Stub() {
    override fun ping(): String = "Shizuku bridge connected\nuid=${Process.myUid()} pid=${Process.myPid()}"

    override fun launchApp(packageName: String, displayId: Int): String {
        if (!packageName.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))) return "Rejected invalid package name"
        if (displayId < 0) return "Invalid display ID"
        return runCommand("/system/bin/am", "start", "--display", displayId.toString(),
            "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-p", packageName)
    }

    /** Captures one frame from the selected display. JPEG compression keeps Binder payloads small. */
    override fun captureDisplay(displayId: Int): ByteArray {
        if (displayId < 0) return byteArrayOf()
        return try {
            val process = ProcessBuilder("/system/bin/screencap", "-d", displayId.toString(), "-p")
                .redirectErrorStream(true).start()
            val png = process.inputStream.use { it.readBytes() }
            if (process.waitFor() != 0 || png.isEmpty()) return byteArrayOf()
            val source = BitmapFactory.decodeByteArray(png, 0, png.size) ?: return byteArrayOf()
            val maxWidth = 720
            val scaled = if (source.width > maxWidth) {
                val h = (source.height * (maxWidth.toFloat() / source.width)).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(source, maxWidth, h, true).also { if (it !== source) source.recycle() }
            } else source
            ByteArrayOutputStream().use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 58, out)
                if (!scaled.isRecycled) scaled.recycle()
                out.toByteArray()
            }
        } catch (e: Exception) {
            Log.e("GyroVR", "Display capture failed", e)
            byteArrayOf()
        }
    }

    /** Injects a standard Android key event into the chosen display. */
    override fun sendKeyEvent(displayId: Int, keyCode: Int): String {
        if (displayId < 0 || keyCode !in 0..288) return "Invalid display or key code"
        return runCommand("/system/bin/input", "-d", displayId.toString(), "keyevent", keyCode.toString())
    }

    private fun runCommand(vararg args: String): String = try {
        val process = ProcessBuilder(*args).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
        val code = process.waitFor()
        "exit=$code\n$output"
    } catch (e: Exception) { "Command failed: ${e.message}" }

    override fun destroy() {
        Log.i("GyroVR", "Shizuku shell service destroyed")
        System.exit(0)
    }
}
