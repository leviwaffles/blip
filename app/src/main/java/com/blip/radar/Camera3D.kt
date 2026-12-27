package com.blip.radar

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * An orbit camera around the radar disk. World axes: x right, y up, z forward (the top of the
 * 2D radar). The disk has radius 1 and lies at y = 0. [yaw] and [pitch] are in degrees;
 * pitch 90 looks straight down, which matches the 2D radar.
 */
class Camera3D {
    var yaw = 0f
    var pitch = DEFAULT_PITCH
    var distance = DEFAULT_DISTANCE

    private var ex = 0f; private var ey = 0f; private var ez = 0f
    private var fx = 0f; private var fy = 0f; private var fz = 0f
    private var rx = 0f; private var rz = 0f
    private var ux = 0f; private var uy = 0f; private var uz = 0f
    private var focal = 1f
    private var cx = 0f
    private var cy = 0f

    /** The last projected point. Reused so drawing allocates nothing per point. */
    var sx = 0f; private set
    var sy = 0f; private set
    var depth = 0f; private set

    fun setViewport(width: Float, height: Float) {
        cx = width / 2f
        cy = height / 2f
        focal = minOf(width, height) / 2f / tan(Math.toRadians(FOV_DEGREES / 2.0)).toFloat()
    }

    /** Call once per frame after changing yaw, pitch or distance. */
    fun update() {
        val p = Math.toRadians(pitch.coerceIn(MIN_PITCH, MAX_PITCH).toDouble())
        val y = Math.toRadians(yaw.toDouble())
        val ty = TARGET_Y.toFloat()
        ex = (-distance * cos(p) * sin(y)).toFloat()
        ey = (ty + distance * sin(p)).toFloat()
        ez = (-distance * cos(p) * cos(y)).toFloat()
        // Forward points from the eye to the target.
        var dx = -ex; var dy = ty - ey; var dz = -ez
        val fl = sqrt(dx * dx + dy * dy + dz * dz)
        dx /= fl; dy /= fl; dz /= fl
        fx = dx; fy = dy; fz = dz
        // Right = worldUp x forward, flat on the ground.
        val rl = sqrt(fz * fz + fx * fx)
        rx = fz / rl; rz = -fx / rl
        // Up = forward x right.
        ux = fy * rz
        uy = fz * rx - fx * rz
        uz = -fy * rx
    }

    /** Projects a world point. Returns false when it is behind the camera. Results in [sx], [sy], [depth]. */
    fun project(x: Float, y: Float, z: Float): Boolean {
        val vx = x - ex; val vy = y - ey; val vz = z - ez
        val d = vx * fx + vy * fy + vz * fz
        if (d < NEAR) return false
        val px = vx * rx + vz * rz
        val py = vx * ux + vy * uy + vz * uz
        sx = cx + focal * px / d
        sy = cy - focal * py / d
        depth = d
        return true
    }

    /** Pixels per world unit at [depth]. */
    fun scaleAt(depth: Float): Float = focal / depth

    companion object {
        const val FOV_DEGREES = 50.0
        const val MIN_PITCH = 8f
        const val MAX_PITCH = 89f
        const val DEFAULT_PITCH = 34f
        const val DEFAULT_DISTANCE = 2.35f
        const val MIN_DISTANCE = 1.4f
        const val MAX_DISTANCE = 6f
        const val TARGET_Y = 0.12
        const val NEAR = 0.05f
    }
}
