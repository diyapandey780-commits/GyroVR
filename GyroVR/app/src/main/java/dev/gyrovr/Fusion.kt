package dev.gyrovr

import kotlin.math.*

/** Unit quaternion, rotates controller/head coordinates into world coordinates (Y is up). */
data class Quat(val w: Float, val x: Float, val y: Float, val z: Float) {
    operator fun times(o: Quat) = Quat(
        w * o.w - x * o.x - y * o.y - z * o.z,
        w * o.x + x * o.w + y * o.z - z * o.y,
        w * o.y - x * o.z + y * o.w + z * o.x,
        w * o.z + x * o.y - y * o.x + z * o.w,
    )
    fun conjugate() = Quat(w, -x, -y, -z)
    fun normalized(): Quat {
        val n = sqrt(w * w + x * x + y * y + z * z)
        return Quat(w / n, x / n, y / n, z / n)
    }
    fun rotate(vx: Float, vy: Float, vz: Float): FloatArray {
        val r = this * Quat(0f, vx, vy, vz) * conjugate()
        return floatArrayOf(r.x, r.y, r.z)
    }
    companion object {
        val IDENTITY = Quat(1f, 0f, 0f, 0f)
        fun axisAngle(x: Float, y: Float, z: Float, angle: Float): Quat {
            val s = sin(angle / 2)
            return Quat(cos(angle / 2), x * s, y * s, z * s)
        }
    }
}

/**
 * Complementary filter: integrate the gyro, then nudge pitch and roll towards gravity.
 * Yaw has no absolute reference (no magnetometer), so it drifts and needs recentring.
 */
class Fusion(private val gain: Float = 0.5f) {
    private var q = Quat.IDENTITY
    private var yawOffset = Quat.IDENTITY
    private val accel = floatArrayOf(0f, 0f, 0f)
    private val bias = floatArrayOf(0f, 0f, 0f)
    private var lastNanos = 0L
    private var stillSeconds = 0f
    @Volatile var sensitivity: Float = 1f

    @Synchronized fun onAccel(x: Float, y: Float, z: Float) {
        accel[0] = x; accel[1] = y; accel[2] = z
    }

    /** Gyro rates in rad/s. */
    @Synchronized fun onGyro(x: Float, y: Float, z: Float, nanos: Long) {
        val dt = (nanos - lastNanos) / 1e9f
        val first = lastNanos == 0L
        lastNanos = nanos
        if (first || dt <= 0f || dt > 0.1f) return

        val g = sqrt(accel[0] * accel[0] + accel[1] * accel[1] + accel[2] * accel[2])
        val gravityOnly = abs(g - 9.81f) < 1.5f

        // Learn the gyro's zero offset while the controller is resting.
        val still = gravityOnly && abs(x - bias[0]) < 0.04f && abs(y - bias[1]) < 0.04f && abs(z - bias[2]) < 0.04f
        stillSeconds = if (still) stillSeconds + dt else 0f
        if (stillSeconds > 1f) {
            val a = min(dt, 0.05f)
            bias[0] += a * (x - bias[0]); bias[1] += a * (y - bias[1]); bias[2] += a * (z - bias[2])
        }

        var wx = (x - bias[0]) * sensitivity
        var wy = (y - bias[1]) * sensitivity
        var wz = (z - bias[2]) * sensitivity
        if (gravityOnly) {
            val up = q.conjugate().rotate(0f, 1f, 0f)
            val ax = accel[0] / g; val ay = accel[1] / g; val az = accel[2] / g
            wx += gain * (ay * up[2] - az * up[1])
            wy += gain * (az * up[0] - ax * up[2])
            wz += gain * (ax * up[1] - ay * up[0])
        }
        val rate = sqrt(wx * wx + wy * wy + wz * wz)
        if (rate > 1e-6f) q = (q * Quat.axisAngle(wx / rate, wy / rate, wz / rate, rate * dt)).normalized()
    }

    /** Make the current heading "forward". Pitch and roll stay tied to gravity. */
    @Synchronized fun resetCalibration() {
        q = Quat.IDENTITY
        yawOffset = Quat.IDENTITY
        bias.fill(0f)
        lastNanos = 0L
        stillSeconds = 0f
    }

    @Synchronized fun recenter() {
        val f = q.rotate(0f, 0f, -1f)
        yawOffset = Quat.axisAngle(0f, 1f, 0f, -atan2(-f[0], -f[2]))
    }

    @Synchronized fun orientation(): Quat = (yawOffset * q).normalized()
}
