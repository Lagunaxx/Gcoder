package com.example.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

enum class ShadingMode {
    SOLID,       // Сплошной с затенением
    WIREFRAME,   // Режим сетки / каркас
    TRANSPARENT  // Полупрозрачный
}

data class Segment(
    val x0: Double,
    val y0: Double,
    val z0: Double,
    val x1: Double,
    val y1: Double,
    val z1: Double,
    val toolD: Double,
    val toolColor: String,
    val rapid: Boolean,
    val arc: Boolean = false,
    val cx: Double = 0.0,
    val cy: Double = 0.0,
    val cw: Boolean = true,
    val drill: Boolean = false,
    var collision: Boolean = false,
    var collisionReason: String = "",
    val spindleOn: Boolean = true,
    val cmdIndex: Int = -1,
    val executedIndex: Int = -1,
    val probe: Boolean = false,
    val feed: Double = 0.0
) {
    /**
     * Returns (radius, startAngleRad, signedDeltaAngleRad) for arc segments, or null if not an arc
     * or degenerate. Full circles (|a1 - a0| < 1e-7) sweep ±2π matching [cw].
     */
    fun arcAngles(): Triple<Double, Double, Double>? {
        if (!arc) return null
        val r = hypot(x0 - cx, y0 - cy)
        if (!r.isFinite() || r <= 1e-6) return null
        val a0 = atan2(y0 - cy, x0 - cx)
        val a1 = atan2(y1 - cy, x1 - cx)
        var da = a1 - a0
        if (abs(da) < 1e-7) {
            da = if (cw) -2.0 * PI else 2.0 * PI
        } else if (cw) {
            while (da > 0.0) da -= 2.0 * PI
        } else {
            while (da < 0.0) da += 2.0 * PI
        }
        return Triple(r, a0, da)
    }

    /** Exact 3D travel length of this segment in mm. */
    fun lengthMm(): Double {
        val dz = z1 - z0
        val arcInfo = arcAngles()
        if (arcInfo != null) {
            val (r, _, da) = arcInfo
            return hypot(abs(da) * r, dz)
        }
        val dx = x1 - x0
        val dy = y1 - y0
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    /** Interpolated tool-center position (x, y, z) at normalized progress [t] in 0..1. */
    fun pointAt(t: Double): Triple<Double, Double, Double> {
        val u = t.coerceIn(0.0, 1.0)
        if (u <= 0.0) return Triple(x0, y0, z0)
        if (u >= 1.0) return Triple(x1, y1, z1)
        val z = z0 + (z1 - z0) * u
        val arcInfo = arcAngles()
        if (arcInfo != null) {
            val (r, a0, da) = arcInfo
            val a = a0 + da * u
            return Triple(cx + r * cos(a), cy + r * sin(a), z)
        }
        return Triple(x0 + (x1 - x0) * u, y0 + (y1 - y0) * u, z)
    }

    /** Effective feedrate in mm/min used for playback speed calculation. */
    fun effectiveFeedMmPerMin(rapidFeedMmPerMin: Double = 1500.0): Double {
        if (rapid) return rapidFeedMmPerMin
        return if (feed.isFinite() && feed > 0.0) feed else 200.0
    }
}

data class CollisionInfo(
    val cmdIndex: Int,
    val reason: String,
    val x: Double,
    val y: Double,
    val z: Double,
    val gLineIndex: Int = -1,
    val nLabel: String = ""
)

data class SimulationStats(
    val cutLen: Double = 0.0,
    val rapidLen: Double = 0.0,
    val zMin: Double = 0.0,
    val collisionCount: Int = 0,
    val collisions: List<CollisionInfo> = emptyList(),
    val executedSteps: Int = 0,
    val estTimeMinutes: Double = 0.0,
    val removedVolumeCm3: Double = 0.0,
    val a: Double = 0.0,
    val b: Double = 0.0,
    val c: Double = 0.0,
    val usedGpu: Boolean = false,
    val computeTimeMs: Long = 0L
)

data class SimSettings(
    val autoVoxelXy: Boolean = false,
    val voxelXy: Double = 1.5,
    val voxelZ: Double = 1.0,
    val showToolpath: Boolean = true,
    val showMaterial: Boolean = true,
    val shadingMode: ShadingMode = ShadingMode.SOLID,
    val transparency: Float = 0.45f,
    val rapidLineWidth: Float = 1.5f,
    val feedLineWidth: Float = 3.5f,
    val rapidDash: Boolean = true,
    val ignoreRapidInMaterial: Boolean = false,
    val unrollLoops: Boolean = false,
    val stepLimit: Int = 0,
    val cutStepInDiameters: Double = 1.0
)

data class Bounds3D(
    val minX: Double = -10.0,
    val minY: Double = -10.0,
    val minZ: Double = -10.0,
    val maxX: Double = 100.0,
    val maxY: Double = 100.0,
    val maxZ: Double = 20.0
)
