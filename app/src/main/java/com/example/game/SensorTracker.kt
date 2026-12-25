package com.example.game

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Tracks 360-degree camera aim orientation for Single-Player using the back camera's
 * true device -Z forward vector projected onto the horizontal world plane.
 *
 * Fixes the Landscape gimbal-lock bug where Display.ROTATION_90 / ROTATION_270
 * remapped screen Y to vertical world Up, causing Euler azimuth to jump and slide
 * whenever the phone was tilted slightly. Completely independent of Multiplayer.
 */
class SensorTracker(
    context: Context,
    private val onOrientationChanged: (yawDeg: Float, pitchDeg: Float) -> Unit
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    // Prefer GAME_ROTATION_VECTOR (gyro+accel) to avoid indoor magnetometer drift.
    private val rotationSensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    private val rotationMatrix = FloatArray(9)

    private var baselineYawDeg: Float? = null
    private var lastRawYawDeg: Float = 0f
    private var lastPitchDeg: Float = 0f
    private var started = false

    val hasHardwareSensor: Boolean
        get() = rotationSensor != null

    fun start() {
        if (started || rotationSensor == null || sensorManager == null) return
        baselineYawDeg = null
        started = true
        sensorManager.registerListener(this, rotationSensor, SensorManager.SENSOR_DELAY_GAME)
    }

    fun stop() {
        if (!started) return
        started = false
        sensorManager?.unregisterListener(this)
    }

    fun recenter() {
        baselineYawDeg = lastRawYawDeg
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_GAME_ROTATION_VECTOR &&
            event.sensor.type != Sensor.TYPE_ROTATION_VECTOR
        ) return

        SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
        val (rawYaw, rawPitch) = computeBackCameraYawPitchFromRotationMatrix(
            r = rotationMatrix,
            fallbackYawDeg = lastRawYawDeg,
            maxPitchDeg = 65f
        )

        lastRawYawDeg = rawYaw
        if (baselineYawDeg == null) {
            baselineYawDeg = rawYaw
        }

        val relativeYaw = normalizeAngle(rawYaw - (baselineYawDeg ?: 0f))
        lastPitchDeg = rawPitch
        onOrientationChanged(relativeYaw, rawPitch)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        fun normalizeAngle(angle: Float): Float {
            if (!angle.isFinite()) return 0f
            var a = angle % 360f
            if (a > 180f) a -= 360f
            if (a < -180f) a += 360f
            return a
        }

        /**
         * Extracts rotation-mode-independent back-camera yaw & pitch from Android's
         * 3x3 row-major rotation matrix (SensorManager.getRotationMatrixFromVector).
         *
         * Device back camera looks along -Z regardless of Portrait or Landscape lock,
         * so world forward = (-R[2], -R[5], -R[8]) avoids Euler gimbal lock completely.
         * Returns (yawDeg CW from forward reference, pitchDeg positive looking up).
         */
        fun computeBackCameraYawPitchFromRotationMatrix(
            r: FloatArray,
            fallbackYawDeg: Float = 0f,
            maxPitchDeg: Float = 65f
        ): Pair<Float, Float> {
            if (r.size < 9) return normalizeAngle(fallbackYawDeg) to 0f
            val fx = -r[2]
            val fy = -r[5]
            val fz = -r[8]
            if (!fx.isFinite() || !fy.isFinite() || !fz.isFinite()) {
                return normalizeAngle(fallbackYawDeg) to 0f
            }

            val horiz = hypot(fx.toDouble(), fy.toDouble())
            val yawDeg = if (horiz > 0.08) {
                normalizeAngle(Math.toDegrees(atan2(fx.toDouble(), fy.toDouble())).toFloat())
            } else {
                // Hold last stable heading near straight zenith/nadir.
                normalizeAngle(fallbackYawDeg)
            }
            val pitchDeg = Math.toDegrees(atan2(fz.toDouble(), horiz)).toFloat()
                .coerceIn(-maxPitchDeg, maxPitchDeg)
            return yawDeg to pitchDeg
        }
    }
}
