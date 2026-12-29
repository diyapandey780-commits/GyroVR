import dev.gyrovr.*
import kotlin.math.*

fun run(f: Fusion, seconds: Float, gyro: FloatArray, accel: FloatArray, start: Long): Long {
    var t = start
    repeat((seconds * 250).toInt()) {
        t += 4_000_000
        f.onAccel(accel[0], accel[1], accel[2])
        f.onGyro(gyro[0], gyro[1], gyro[2], t)
    }
    return t
}
fun check(name: String, v: FloatArray, x: Float, y: Float, z: Float) {
    val err = maxOf(abs(v[0] - x), abs(v[1] - y), abs(v[2] - z))
    println("${if (err < 0.05f) "PASS" else "FAIL"} $name (error $err)")
    if (err >= 0.05f) kotlin.system.exitProcess(1)
}
fun main() {
    val flat = floatArrayOf(0f, 9.81f, 0f)
    val zero = floatArrayOf(0f, 0f, 0f)
    var f = Fusion()
    // +90 degrees of yaw (turn left) makes forward point to -X.
    run(f, 1f, floatArrayOf(0f, (PI / 2).toFloat(), 0f), flat, 1)
    check("yaw left", f.orientation().rotate(0f, 0f, -1f), -1f, 0f, 0f)
    f.recenter()
    check("recenter", f.orientation().rotate(0f, 0f, -1f), 0f, 0f, -1f)
    // Held 30 degrees nose-up: gravity alone should find the pitch.
    f = Fusion()
    run(f, 20f, zero, floatArrayOf(0f, 9.81f * cos(PI / 6).toFloat(), -9.81f * 0.5f), 1)
    val fwd = f.orientation().rotate(0f, 0f, -1f)
    check("gravity pitch", fwd, 0f, fwd[1].let { if (it > 0) 0.5f else -0.5f }, -0.866f)
    println("pitch direction: forward.y = ${fwd[1]}")
    // Constant gyro offset while resting must not keep turning the view.
    f = Fusion()
    val t = run(f, 30f, floatArrayOf(0f, 0.02f, 0f), flat, 1)
    val before = f.orientation().rotate(0f, 0f, -1f)
    run(f, 30f, floatArrayOf(0f, 0.02f, 0f), flat, t)
    val after = f.orientation().rotate(0f, 0f, -1f)
    check("bias removed", after, before[0], before[1], before[2])
}
