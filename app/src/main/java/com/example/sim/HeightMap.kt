package com.example.sim

import kotlin.math.*

/**
 * High-performance flat FloatArray heightmap supporting up to 400x400 resolution (160,000 cells,
 * 640 KB RAM) with exact analytical swept-capsule cutting for lines and ramps.
 */
class HeightMap(
    val xMin: Double,
    val yMin: Double,
    val xMax: Double,
    val yMax: Double,
    val zTop: Double,
    val zBottom: Double,
    val voxelXy: Double = 1.0,
    val voxelZ: Double = 1.0
) {
    val w = max(xMax - xMin, 1e-4)
    val h = max(yMax - yMin, 1e-4)

    // True user-requested cell resolution up to 512x512 (GPU Z-buffer handles 262k cells effortlessly)
    val nx = max(1, ceil(w / max(voxelXy, 0.05)).toInt()).coerceIn(10, MAX_RES)
    val ny = max(1, ceil(h / max(voxelXy, 0.05)).toInt()).coerceIn(10, MAX_RES)

    val dx = w / nx
    val dy = h / ny
    private val invDx = 1.0 / dx
    private val invDy = 1.0 / dy
    private val zTopF = zTop.toFloat()
    private val zBottomF = zBottom.toFloat()
    private val cellArea = dx * dy

    /** Contiguous row-major height grid: index = ix * ny + iy. */
    val heights = FloatArray(nx * ny) { zTopF }

    var removedVolume = 0.0
        private set
    var minZ = zTop
        private set

    /** Monotonically increasing revision incremented whenever any height cell changes. */
    var version: Long = 0L
        private set

    fun heightAt(ix: Int, iy: Int): Double = heights[ix * ny + iy].toDouble()

    fun copy(): HeightMap {
        val next = HeightMap(xMin, yMin, xMax, yMax, zTop, zBottom, voxelXy, voxelZ)
        System.arraycopy(this.heights, 0, next.heights, 0, this.heights.size)
        next.removedVolume = this.removedVolume
        next.minZ = this.minZ
        next.version = this.version
        return next
    }

    /** Replaces height data directly with a GPU readback result and bumps revision. */
    fun applyGpuResult(newHeights: FloatArray, newRemovedVolume: Double, newMinZ: Double) {
        if (newHeights.size == heights.size) {
            System.arraycopy(newHeights, 0, heights, 0, heights.size)
            removedVolume = newRemovedVolume
            minZ = newMinZ
            version++
        }
    }

    /** Copies cell data into an existing same-sized target or allocates a new copy. */
    fun copyInto(target: HeightMap?): HeightMap {
        if (target == null || target.nx != nx || target.ny != ny ||
            target.xMin != xMin || target.yMin != yMin ||
            target.zTop != zTop || target.zBottom != zBottom
        ) {
            return copy()
        }
        System.arraycopy(this.heights, 0, target.heights, 0, this.heights.size)
        target.removedVolume = this.removedVolume
        target.minZ = this.minZ
        target.version = this.version
        return target
    }

    private fun idx(x: Double): Int = ((x - xMin) * invDx).toInt().coerceIn(0, nx - 1)
    private fun idy(y: Double): Int = ((y - yMin) * invDy).toInt().coerceIn(0, ny - 1)

    fun inBounds(x: Double, y: Double): Boolean = x in xMin..xMax && y in yMin..yMax

    fun cutDisc(cx: Double, cy: Double, z: Double, radius: Double) {
        if (radius <= 0.0 || z >= zTop - 1e-5) return
        val r2 = radius * radius
        val ix0 = idx(cx - radius)
        val ix1 = idx(cx + radius)
        val iy0 = idy(cy - radius)
        val iy1 = idy(cy + radius)
        val targetZ = max(z, zBottom).toFloat()
        val eps = 1e-5f
        var changed = false

        for (ix in ix0..ix1) {
            val px = xMin + (ix + 0.5) * dx
            val diffX = px - cx
            val dx2 = diffX * diffX
            if (dx2 > r2) continue
            val maxDy2 = r2 - dx2
            val rowOff = ix * ny
            for (iy in iy0..iy1) {
                val py = yMin + (iy + 0.5) * dy
                val diffY = py - cy
                if (diffY * diffY <= maxDy2) {
                    val cellIdx = rowOff + iy
                    val old = heights[cellIdx]
                    if (targetZ < old - eps) {
                        removedVolume += (old - targetZ) * cellArea
                        heights[cellIdx] = targetZ
                        if (targetZ < minZ) minZ = targetZ.toDouble()
                        changed = true
                    }
                }
            }
        }
        if (changed) version++
    }

    /**
     * Exact analytical swept-capsule cut: visits every grid cell in the segment's AABB at most once.
     * Supports both constant-Z planar cuts and linear Z ramps with zero discrete-step scalloping.
     */
    fun cutLine(x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double, radius: Double) {
        if (radius <= 0.0) return
        val zLow = min(z0, z1)
        if (zLow >= zTop - 1e-5) return

        val vx = x1 - x0
        val vy = y1 - y0
        val vz = z1 - z0
        val len2 = vx * vx + vy * vy
        if (len2 < 1e-8) {
            cutDisc(x1, y1, zLow, radius)
            return
        }

        val r2 = radius * radius
        val minBx = min(x0, x1) - radius
        val maxBx = max(x0, x1) + radius
        val minBy = min(y0, y1) - radius
        val maxBy = max(y0, y1) + radius
        if (maxBx < xMin || minBx > xMax || maxBy < yMin || minBy > yMax) return

        val ix0 = idx(minBx)
        val ix1 = idx(maxBx)
        val iy0 = idy(minBy)
        val iy1 = idy(maxBy)
        val invLen2 = 1.0 / len2
        val isFlat = abs(vz) < 1e-5
        val flatZ = max(z0, zBottom).toFloat()
        val eps = 1e-5f
        val r2OverLen2 = r2 * invLen2
        var changed = false

        for (ix in ix0..ix1) {
            val px = xMin + (ix + 0.5) * dx
            val rx = px - x0
            val rx2 = rx * rx
            val rowOff = ix * ny
            val rxVx = rx * vx

            for (iy in iy0..iy1) {
                val py = yMin + (iy + 0.5) * dy
                val ry = py - y0

                val targetZ: Float
                if (isFlat) {
                    val dot = rxVx + ry * vy
                    var t = dot * invLen2
                    if (t < 0.0) t = 0.0 else if (t > 1.0) t = 1.0
                    val qx = rx - vx * t
                    val qy = ry - vy * t
                    if (qx * qx + qy * qy > r2) continue
                    targetZ = flatZ
                } else {
                    // Solve |r - v*t|^2 <= r^2 to find exact interval [tStart, tEnd] covered by cutter disc
                    val b = (rxVx + ry * vy) * invLen2
                    val c = (rx2 + ry * ry) * invLen2 - r2OverLen2
                    val disc = b * b - c
                    if (disc < 0.0) continue
                    val root = sqrt(disc)
                    val tStart = max(0.0, b - root)
                    val tEnd = min(1.0, b + root)
                    if (tStart > tEnd) continue
                    val bestT = if (vz < 0.0) tEnd else tStart
                    targetZ = max(z0 + vz * bestT, zBottom).toFloat()
                }

                val cellIdx = rowOff + iy
                val old = heights[cellIdx]
                if (targetZ < old - eps) {
                    removedVolume += (old - targetZ) * cellArea
                    heights[cellIdx] = targetZ
                    if (targetZ < minZ) minZ = targetZ.toDouble()
                    changed = true
                }
            }
        }
        if (changed) version++
    }

    /**
     * Sweeps an arc using chordal segments passed into the exact analytical [cutLine].
     * Much faster and smoother than densely stamped discs.
     */
    fun cutArc(cx: Double, cy: Double, r: Double, a0: Double, a1: Double, z0: Double, z1: Double, radius: Double, cw: Boolean) {
        if (radius <= 0.0 || r <= 1e-6) {
            cutDisc(cx, cy, min(z0, z1), radius)
            return
        }
        var da = a1 - a0
        if (cw) {
            while (da > 0) da -= 2.0 * Math.PI
        } else {
            while (da < 0) da += 2.0 * Math.PI
        }
        val absDa = abs(da)
        // Choose chord error <= 0.25 * dx (min 0.05 mm) for crisp circular arcs without wasted segments
        val maxSag = max(min(dx, dy) * 0.25, 0.05)
        val maxAngle = if (r > maxSag) 2.0 * acos((1.0 - maxSag / r).coerceIn(-1.0, 1.0)) else 0.25
        val n = max(4, min(180, ceil(absDa / max(maxAngle, 0.035)).toInt()))

        var prevX = cx + r * cos(a0)
        var prevY = cy + r * sin(a0)
        var prevZ = z0
        for (i in 1..n) {
            val t = i.toDouble() / n
            val a = a0 + da * t
            val curX = cx + r * cos(a)
            val curY = cy + r * sin(a)
            val curZ = z0 + (z1 - z0) * t
            cutLine(prevX, prevY, prevZ, curX, curY, curZ, radius)
            prevX = curX
            prevY = curY
            prevZ = curZ
        }
    }

    fun cutDrill(cx: Double, cy: Double, zTopDrill: Double, zBottom: Double, radius: Double) {
        cutDisc(cx, cy, zBottom, radius)
    }

    fun maxHeightInDisc(cx: Double, cy: Double, radius: Double): Double {
        if (radius <= 0.0) {
            return if (inBounds(cx, cy)) heights[idx(cx) * ny + idy(cy)].toDouble() else -1e9
        }
        val r2 = radius * radius
        if (cx + radius < xMin || cx - radius > xMax || cy + radius < yMin || cy - radius > yMax) {
            return -1e9
        }
        val ix0 = idx(cx - radius)
        val ix1 = idx(cx + radius)
        val iy0 = idy(cy - radius)
        val iy1 = idy(cy + radius)
        var maxVal = -1e9
        var inside = false
        val zTopEps = zTopF - 1e-5f

        for (ix in ix0..ix1) {
            val px = xMin + (ix + 0.5) * dx
            val diffX = px - cx
            val dx2 = diffX * diffX
            if (dx2 > r2) continue
            val maxDy2 = r2 - dx2
            val rowOff = ix * ny
            for (iy in iy0..iy1) {
                val py = yMin + (iy + 0.5) * dy
                val diffY = py - cy
                if (diffY * diffY <= maxDy2) {
                    inside = true
                    val zval = heights[rowOff + iy]
                    if (zval >= zTopEps) return zTop // Cannot exceed stock top: instant early exit!
                    if (zval > maxVal) maxVal = zval.toDouble()
                }
            }
        }
        return if (inside) maxVal else -1e9
    }

    companion object {
        const val MAX_RES = 512
    }
}
