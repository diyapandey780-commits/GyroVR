package dev.gyrovr

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.InputDevice

/** Reads motion sensors Android exposes for a paired game controller. */
class ControllerImu(val fusion: Fusion) : SensorEventListener {
    private var manager: SensorManager? = null
    val gyro = floatArrayOf(0f, 0f, 0f)
    val accel = floatArrayOf(0f, 0f, 0f)
    var samples = 0L
        private set
    var selectedDeviceId: Int? = null
        private set

    /** Starts a selected controller, or automatically chooses the first supported controller. */
    fun start(preferredDeviceId: Int? = null, sensitivity: Float = 1f,
              invertX: Boolean = false, invertY: Boolean = false, invertZ: Boolean = false): String? {
        stop()
        fusion.sensitivity = sensitivity.coerceIn(0.25f, 3f)
        val devices = InputDevice.getDeviceIds().toList().mapNotNull { InputDevice.getDevice(it) }
            .filter { !it.isVirtual }
        val ordered = if (preferredDeviceId != null) {
            devices.filter { it.id == preferredDeviceId } + devices.filter { it.id != preferredDeviceId }
        } else devices
        for (device in ordered) {
            val sm = device.sensorManager
            val g = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) ?: continue
            val a = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: continue
            activeInversions = booleanArrayOf(invertX, invertY, invertZ)
            sm.registerListener(this, a, SensorManager.SENSOR_DELAY_GAME)
            sm.registerListener(this, g, SensorManager.SENSOR_DELAY_GAME)
            manager = sm
            selectedDeviceId = device.id
            return device.name
        }
        return null
    }

    fun stop() {
        manager?.unregisterListener(this)
        manager = null
        selectedDeviceId = null
    }

    private var activeInversions = booleanArrayOf(false, false, false)

    override fun onSensorChanged(e: SensorEvent) {
        if (e.sensor.type == Sensor.TYPE_ACCELEROMETER) {
            e.values.copyInto(accel, 0, 0, 3)
            fusion.onAccel(e.values[0], e.values[1], e.values[2])
        } else {
            gyro[0] = e.values[0] * if (activeInversions[0]) -1f else 1f
            gyro[1] = e.values[1] * if (activeInversions[1]) -1f else 1f
            gyro[2] = e.values[2] * if (activeInversions[2]) -1f else 1f
            fusion.onGyro(gyro[0], gyro[1], gyro[2], e.timestamp)
            samples++
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        fun supportedDevices(): List<InputDevice> = InputDevice.getDeviceIds().toList().mapNotNull { InputDevice.getDevice(it) }
            .filter { device ->
                if (device.isVirtual) false else try {
                    val sm = device.sensorManager
                    sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null &&
                        sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null
                } catch (_: Exception) { false }
            }
    }
}
