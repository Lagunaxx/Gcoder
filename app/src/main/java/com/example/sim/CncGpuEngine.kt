package com.example.sim

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import com.example.model.Segment
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.*

/**
 * Offscreen OpenGL ES 2.0 GPU milling & collision engine.
 *
 * Keeps the entire heightmap inside GPU VRAM as an RGBA8 color attachment paired with a
 * hardware Z-buffer (GL_LESS) so every cut rasterizes ONLY the pixels under its capsule with
 * zero ping-pong copies and zero mid-simulation CPU readbacks.
 *
 * Collision checks (RAPID in material / FEED with spindle off) execute directly on the GPU
 * against the live heightmap texture, writing only 1 byte flag per segment into a tiny
 * collision FBO. Only at the very end of the batch are the compact collision flags and the
 * final heightmap read back once into RAM.
 */
object CncGpuEngine {

    data class BatchResult(
        val collisions: BooleanArray,
        val heights: FloatArray,
        val removedVolume: Double,
        val minZ: Double
    )

    /** Packs normalized height [0..1] into two 8-bit unsigned bytes (65,536 discrete levels). */
    fun encodeHeight16(normHeight: Double): Int {
        val clamped = normHeight.coerceIn(0.0, 1.0)
        return (clamped * 65535.0).roundToInt().coerceIn(0, 65535)
    }

    /** Unpacks two 8-bit unsigned bytes back to world Z coordinate. */
    fun decodeHeight16(hiUnsigned: Int, loUnsigned: Int, zBottom: Double, zSpan: Double): Double {
        val q = ((hiUnsigned and 0xFF) shl 8) or (loUnsigned and 0xFF)
        return zBottom + (q / 65535.0) * zSpan
    }

    /**
     * Executes all cutting moves and collision checks for [segments] on an offscreen EGL/GLES2.0
     * context. Returns `null` if EGL/GLES is unavailable (e.g. headless JVM or restricted device),
     * letting callers fall back transparently to the CPU analytical engine.
     */
    fun executeBatch(
        xMin: Double,
        yMin: Double,
        xMax: Double,
        yMax: Double,
        zTop: Double,
        zBottom: Double,
        nx: Int,
        ny: Int,
        segments: List<Segment>,
        checkCollisions: Boolean,
        ignoreRapidInMaterial: Boolean
    ): BatchResult? {
        if (nx <= 1 || ny <= 1 || segments.isEmpty()) return null
        val w = max(xMax - xMin, 1e-4)
        val h = max(yMax - yMin, 1e-4)
        val zSpan = max(zTop - zBottom, 1e-4)
        val dx = w / nx
        val dy = h / ny
        val cellArea = dx * dy

        var display: EGLDisplay? = null
        var context: EGLContext? = null
        var surface: EGLSurface? = null
        var heightFbo = 0
        var heightTex = 0
        var depthRb = 0
        var colFbo = 0
        var colTex = 0
        var cutProgram = 0
        var colProgram = 0

        try {
            val d = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (d == null || d == EGL14.EGL_NO_DISPLAY) return null
            display = d
            val version = IntArray(2)
            if (!EGL14.eglInitialize(d, version, 0, version, 1)) return null

            val config = chooseEglConfig(d) ?: return null
            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            val c = EGL14.eglCreateContext(d, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            if (c == null || c == EGL14.EGL_NO_CONTEXT) return null
            context = c

            val pbufAttribs = intArrayOf(
                EGL14.EGL_WIDTH, 16,
                EGL14.EGL_HEIGHT, 16,
                EGL14.EGL_NONE
            )
            val s = EGL14.eglCreatePbufferSurface(d, config, pbufAttribs, 0)
            if (s == null || s == EGL14.EGL_NO_SURFACE) return null
            surface = s

            if (!EGL14.eglMakeCurrent(d, s, s, c)) return null

            // Check max texture size so we stay safely within GPU limits
            val maxTexArr = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxTexArr, 0)
            if (maxTexArr[0] < max(nx, ny)) return null

            // Create Heightmap FBO (RGBA8 16-bit packed height + cut flag, paired with hardware depth buffer)
            heightTex = createRgbaTexture(nx, ny)
            val depthArr = IntArray(1)
            GLES20.glGenRenderbuffers(1, depthArr, 0)
            depthRb = depthArr[0]
            GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, depthRb)
            val exts = GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()
            val depthFmt = if (exts.contains("GL_OES_depth24")) 0x81A6 else GLES20.GL_DEPTH_COMPONENT16
            GLES20.glRenderbufferStorage(GLES20.GL_RENDERBUFFER, depthFmt, nx, ny)
            GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, 0)

            val fboArr = IntArray(1)
            GLES20.glGenFramebuffers(1, fboArr, 0)
            heightFbo = fboArr[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, heightFbo)
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, heightTex, 0
            )
            GLES20.glFramebufferRenderbuffer(
                GLES20.GL_FRAMEBUFFER, GLES20.GL_DEPTH_ATTACHMENT,
                GLES20.GL_RENDERBUFFER, depthRb
            )
            if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                return null
            }

            // Identify segments requiring collision checks
            val cellDiag = hypot(dx, dy)
            val zEpsMm = max(0.02, 4.0 * zSpan / 65535.0)
            val checkSegIndices = IntArray(segments.size) { -1 }
            var checkCount = 0
            if (checkCollisions) {
                for (i in segments.indices) {
                    val s = segments[i]
                    val horizLen = hypot(s.x1 - s.x0, s.y1 - s.y0)
                    val isPureVerticalUp = !s.arc && horizLen < 1e-4 && s.z1 > s.z0 + 1e-5
                    if (s.probe) {
                        if (s.spindleOn) checkSegIndices[i] = checkCount++
                        continue
                    }
                    if (isPureVerticalUp) continue
                    val needsCheck = (s.rapid && !ignoreRapidInMaterial) || (!s.rapid && !s.spindleOn)
                    if (needsCheck && min(s.z0, s.z1) < zTop - zEpsMm) {
                        checkSegIndices[i] = checkCount++
                    }
                }
            }

            val colW = 128
            val colH = if (checkCount > 0) ((checkCount + colW - 1) / colW).coerceAtLeast(1) else 0
            if (checkCount > 0) {
                colTex = createRgbaTexture(colW, colH)
                val cfArr = IntArray(1)
                GLES20.glGenFramebuffers(1, cfArr, 0)
                colFbo = cfArr[0]
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, colFbo)
                GLES20.glFramebufferTexture2D(
                    GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                    GLES20.GL_TEXTURE_2D, colTex, 0
                )
                if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                    return null
                }
                GLES20.glViewport(0, 0, colW, colH)
                GLES20.glClearColor(0f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            }

            cutProgram = createProgram(CUT_VS, CUT_FS)
            colProgram = if (checkCount > 0) createProgram(COL_VS, COL_FS) else 0
            if (cutProgram == 0 || (checkCount > 0 && colProgram == 0)) return null

            val cutPosLoc = GLES20.glGetAttribLocation(cutProgram, "aWorldPos")
            val cutBoundsLoc = GLES20.glGetUniformLocation(cutProgram, "uStockBounds")
            val cutSegALoc = GLES20.glGetUniformLocation(cutProgram, "uSegA")
            val cutSegBLoc = GLES20.glGetUniformLocation(cutProgram, "uSegB")
            val cutRadiusLoc = GLES20.glGetUniformLocation(cutProgram, "uRadius")
            val cutNdcZLoc = GLES20.glGetUniformLocation(cutProgram, "uNdcZ")
            val cutColorLoc = GLES20.glGetUniformLocation(cutProgram, "uColor")

            val colTargetLoc = if (colProgram != 0) GLES20.glGetAttribLocation(colProgram, "aTargetNdc") else -1
            val colWorldLoc = if (colProgram != 0) GLES20.glGetAttribLocation(colProgram, "aWorldPt") else -1
            val colRadiusLoc = if (colProgram != 0) GLES20.glGetAttribLocation(colProgram, "aRadius") else -1
            val colBoundsLoc = if (colProgram != 0) GLES20.glGetUniformLocation(colProgram, "uStockBounds") else -1
            val colTexLoc = if (colProgram != 0) GLES20.glGetUniformLocation(colProgram, "uHeightTex") else -1
            val colEpsLoc = if (colProgram != 0) GLES20.glGetUniformLocation(colProgram, "uEps") else -1

            // Initialize Heightmap FBO to uncut zTop (normZ=1.0 -> R=255, G=255, B=0 uncut, depth=1.0)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, heightFbo)
            GLES20.glViewport(0, 0, nx, ny)
            GLES20.glClearColor(1f, 1f, 0f, 1f)
            GLES20.glClearDepthf(1.0f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

            // Reusable quad buffer (4 vertices * 2 floats = 8 floats)
            val quadFloats = FloatArray(8)
            val quadBuf: FloatBuffer = ByteBuffer.allocateDirect(8 * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer()
            var boundFbo = heightFbo

            fun useCutMode() {
                if (boundFbo != heightFbo) {
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
                    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, heightFbo)
                    GLES20.glViewport(0, 0, nx, ny)
                    boundFbo = heightFbo
                }
                GLES20.glDisable(GLES20.GL_BLEND)
                GLES20.glEnable(GLES20.GL_DEPTH_TEST)
                GLES20.glDepthFunc(GLES20.GL_LESS)
                GLES20.glDepthMask(true)
                GLES20.glUseProgram(cutProgram)
                GLES20.glUniform4f(cutBoundsLoc, xMin.toFloat(), yMin.toFloat(), (1.0 / w).toFloat(), (1.0 / h).toFloat())
            }

            fun drawCapsule(x0: Double, y0: Double, x1: Double, y1: Double, z: Double, radius: Double) {
                if (radius <= 0.0 || z >= zTop - 1e-5) return
                val minBx = min(x0, x1) - radius
                val maxBx = max(x0, x1) + radius
                val minBy = min(y0, y1) - radius
                val maxBy = max(y0, y1) + radius
                if (maxBx < xMin || minBx > xMax || maxBy < yMin || minBy > yMax) return

                val clampedZ = max(z, zBottom)
                val normZ = ((clampedZ - zBottom) / zSpan).coerceIn(0.0, 1.0)
                val q = encodeHeight16(normZ)
                val hi = ((q ushr 8) and 0xFF) / 255f
                val lo = (q and 0xFF) / 255f
                val ndcZ = (q / 65535.0 * 2.0 - 1.0).toFloat()

                // Slight AABB pad (1 cell) prevents edge clipping during rasterization
                val pad = max(dx, dy)
                val qx0 = (max(minBx - pad, xMin)).toFloat()
                val qx1 = (min(maxBx + pad, xMax)).toFloat()
                val qy0 = (max(minBy - pad, yMin)).toFloat()
                val qy1 = (min(maxBy + pad, yMax)).toFloat()

                quadFloats[0] = qx0; quadFloats[1] = qy0
                quadFloats[2] = qx1; quadFloats[3] = qy0
                quadFloats[4] = qx0; quadFloats[5] = qy1
                quadFloats[6] = qx1; quadFloats[7] = qy1
                quadBuf.position(0)
                quadBuf.put(quadFloats)
                quadBuf.position(0)

                GLES20.glUniform2f(cutSegALoc, x0.toFloat(), y0.toFloat())
                GLES20.glUniform2f(cutSegBLoc, x1.toFloat(), y1.toFloat())
                GLES20.glUniform1f(cutRadiusLoc, radius.toFloat())
                GLES20.glUniform1f(cutNdcZLoc, ndcZ)
                GLES20.glUniform4f(cutColorLoc, hi, lo, 1f, 1f)

                GLES20.glEnableVertexAttribArray(cutPosLoc)
                GLES20.glVertexAttribPointer(cutPosLoc, 2, GLES20.GL_FLOAT, false, 0, quadBuf)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            }

            fun cutLineGpu(x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double, radius: Double) {
                if (min(z0, z1) >= zTop - 1e-5) return
                val dz = z1 - z0
                if (abs(dz) < 1e-4 || hypot(x1 - x0, y1 - y0) < 1e-5) {
                    drawCapsule(x0, y0, x1, y1, min(z0, z1), radius)
                } else {
                    // Subdivide 3D ramp into small flat steps; hardware Z-buffer takes exact min
                    val steps = max(4, min(64, ceil(abs(dz) / max(zSpan / 256.0, 0.05)).toInt()))
                    var px = x0; var py = y0; var pz = z0
                    for (k in 1..steps) {
                        val t = k.toDouble() / steps
                        val cx = x0 + (x1 - x0) * t
                        val cy = y0 + (y1 - y0) * t
                        val cz = z0 + dz * t
                        drawCapsule(px, py, cx, cy, min(pz, cz), radius)
                        px = cx; py = cy; pz = cz
                    }
                }
            }

            fun checkCollisionGpu(seg: Segment, checkIdx: Int) {
                if (boundFbo != colFbo) {
                    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, colFbo)
                    GLES20.glViewport(0, 0, colW, colH)
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, heightTex)
                    GLES20.glDisable(GLES20.GL_DEPTH_TEST)
                    GLES20.glDepthMask(false)
                    GLES20.glEnable(GLES20.GL_BLEND)
                    GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE)
                    GLES20.glUseProgram(colProgram)
                    GLES20.glUniform1i(colTexLoc, 0)
                    GLES20.glUniform4f(colBoundsLoc, xMin.toFloat(), yMin.toFloat(), (1.0 / w).toFloat(), (1.0 / h).toFloat())
                    GLES20.glUniform1f(colEpsLoc, (zEpsMm / zSpan).toFloat())
                    boundFbo = colFbo
                }

                // Shrink check radius slightly by cell margin so retracting/moving inside a freshly
                // milled slot or drilled hole never touches uncut boundary texels.
                val rawRadius = max(0.0, seg.toolD * 0.5)
                val cellMargin = min(rawRadius * 0.35, cellDiag * 0.85)
                val checkRadius = max(0.0, rawRadius - cellMargin).toFloat()
                val tx = (((checkIdx % colW) + 0.5f) / colW) * 2f - 1f
                val ty = (((checkIdx / colW) + 0.5f) / colH) * 2f - 1f

                val pts: FloatArray
                val sampleCount: Int
                if (seg.arc) {
                    val r = hypot(seg.x0 - seg.cx, seg.y0 - seg.cy)
                    val a0 = atan2(seg.y0 - seg.cy, seg.x0 - seg.cx)
                    var a1 = atan2(seg.y1 - seg.cy, seg.x1 - seg.cx)
                    if (abs(a1 - a0) < 1e-7) {
                        a1 = a0 + if (!seg.cw) 2.0 * Math.PI else -2.0 * Math.PI
                    }
                    var da = a1 - a0
                    if (seg.cw) {
                        while (da > 0) da -= 2.0 * Math.PI
                    } else {
                        while (da < 0) da += 2.0 * Math.PI
                    }
                    val arcLen = abs(da) * r
                    val step = max(dx * 0.9, 0.35)
                    sampleCount = max(4, min(512, ceil(arcLen / step).toInt() + 1))
                    pts = FloatArray(sampleCount * 6)
                    var write = 0
                    for (k in 0 until sampleCount) {
                        val t = k.toDouble() / (sampleCount - 1)
                        val a = a0 + da * t
                        val px = seg.cx + r * cos(a)
                        val py = seg.cy + r * sin(a)
                        val pz = seg.z0 + (seg.z1 - seg.z0) * t
                        val normZ = ((pz - zBottom) / zSpan).toFloat()
                        pts[write++] = tx
                        pts[write++] = ty
                        pts[write++] = px.toFloat()
                        pts[write++] = py.toFloat()
                        pts[write++] = normZ
                        pts[write++] = checkRadius
                    }
                } else {
                    val len = hypot(seg.x1 - seg.x0, seg.y1 - seg.y0)
                    val step = max(dx * 0.9, 0.35)
                    sampleCount = max(2, min(512, ceil(len / step).toInt() + 1))
                    pts = FloatArray(sampleCount * 6)
                    var write = 0
                    for (k in 0 until sampleCount) {
                        val t = k.toDouble() / (sampleCount - 1)
                        val px = seg.x0 + (seg.x1 - seg.x0) * t
                        val py = seg.y0 + (seg.y1 - seg.y0) * t
                        val pz = seg.z0 + (seg.z1 - seg.z0) * t
                        val normZ = ((pz - zBottom) / zSpan).toFloat()
                        pts[write++] = tx
                        pts[write++] = ty
                        pts[write++] = px.toFloat()
                        pts[write++] = py.toFloat()
                        pts[write++] = normZ
                        pts[write++] = checkRadius
                    }
                }

                val pBuf = ByteBuffer.allocateDirect(pts.size * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer()
                pBuf.put(pts)
                pBuf.position(0)

                val stride = 6 * 4
                GLES20.glEnableVertexAttribArray(colTargetLoc)
                pBuf.position(0)
                GLES20.glVertexAttribPointer(colTargetLoc, 2, GLES20.GL_FLOAT, false, stride, pBuf)
                GLES20.glEnableVertexAttribArray(colWorldLoc)
                pBuf.position(2)
                GLES20.glVertexAttribPointer(colWorldLoc, 3, GLES20.GL_FLOAT, false, stride, pBuf)
                GLES20.glEnableVertexAttribArray(colRadiusLoc)
                pBuf.position(5)
                GLES20.glVertexAttribPointer(colRadiusLoc, 1, GLES20.GL_FLOAT, false, stride, pBuf)
                GLES20.glDrawArrays(GLES20.GL_POINTS, 0, sampleCount)
            }

            // Execute entire segment stream in exact order — ZERO readbacks inside the loop!
            useCutMode()
            val gpuProbeSpindleCollisions = BooleanArray(segments.size)
            for (i in segments.indices) {
                val seg = segments[i]
                if (seg.probe) {
                    if (checkCollisions && seg.spindleOn) gpuProbeSpindleCollisions[i] = true
                    continue // Touch probe never removes material
                }
                val checkIdx = checkSegIndices[i]
                if (checkIdx >= 0) {
                    checkCollisionGpu(seg, checkIdx)
                    continue // Colliding/rapid/spindle-off moves never remove material
                }
                if (seg.rapid || !seg.spindleOn) continue

                useCutMode()
                val radius = seg.toolD * 0.5
                if (seg.drill) {
                    drawCapsule(seg.x1, seg.y1, seg.x1, seg.y1, seg.z1, radius)
                } else if (seg.arc) {
                    val r = hypot(seg.x0 - seg.cx, seg.y0 - seg.cy)
                    if (r <= 1e-6) {
                        drawCapsule(seg.cx, seg.cy, seg.cx, seg.cy, min(seg.z0, seg.z1), radius)
                    } else {
                        val a0 = atan2(seg.y0 - seg.cy, seg.x0 - seg.cx)
                        var a1 = atan2(seg.y1 - seg.cy, seg.x1 - seg.cx)
                        if (abs(a1 - a0) < 1e-7) {
                            a1 = a0 + if (!seg.cw) 2.0 * Math.PI else -2.0 * Math.PI
                        }
                        var da = a1 - a0
                        if (seg.cw) {
                            while (da > 0) da -= 2.0 * Math.PI
                        } else {
                            while (da < 0) da += 2.0 * Math.PI
                        }
                        val maxSag = max(min(dx, dy) * 0.25, 0.05)
                        val maxAngle = if (r > maxSag) 2.0 * acos((1.0 - maxSag / r).coerceIn(-1.0, 1.0)) else 0.25
                        val n = max(4, min(180, ceil(abs(da) / max(maxAngle, 0.035)).toInt()))
                        var prevX = seg.cx + r * cos(a0)
                        var prevY = seg.cy + r * sin(a0)
                        var prevZ = seg.z0
                        for (k in 1..n) {
                            val t = k.toDouble() / n
                            val a = a0 + da * t
                            val curX = seg.cx + r * cos(a)
                            val curY = seg.cy + r * sin(a)
                            val curZ = seg.z0 + (seg.z1 - seg.z0) * t
                            cutLineGpu(prevX, prevY, prevZ, curX, curY, curZ, radius)
                            prevX = curX; prevY = curY; prevZ = curZ
                        }
                    }
                } else {
                    cutLineGpu(seg.x0, seg.y0, seg.z0, seg.x1, seg.y1, seg.z1, radius)
                }
            }

            // ONE tiny readback for all collision flags (typically < 1-4 KB!)
            val collisions = BooleanArray(segments.size)
            if (checkCount > 0) {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, colFbo)
                val colBuf = ByteBuffer.allocateDirect(colW * colH * 4).order(ByteOrder.nativeOrder())
                GLES20.glReadPixels(0, 0, colW, colH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, colBuf)
                colBuf.position(0)
                for (i in segments.indices) {
                    if (gpuProbeSpindleCollisions[i]) {
                        collisions[i] = true
                        continue
                    }
                    val idx = checkSegIndices[i]
                    if (idx >= 0) {
                        val rByte = colBuf.get(idx * 4).toInt() and 0xFF
                        if (rByte > 0) collisions[i] = true
                    }
                }
            }

            // ONE single final readback for the complete heightmap
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, heightFbo)
            val hmBuf = ByteBuffer.allocateDirect(nx * ny * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, nx, ny, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, hmBuf)

            val heights = FloatArray(nx * ny)
            val zTopF = zTop.toFloat()
            var removedVol = 0.0
            var minZ = zTop
            for (iy in 0 until ny) {
                val srcRow = iy * nx * 4
                for (ix in 0 until nx) {
                    val p = srcRow + ix * 4
                    val bFlag = hmBuf.get(p + 2).toInt() and 0xFF
                    val zVal: Double
                    if (bFlag == 0) {
                        zVal = zTop
                    } else {
                        val hi = hmBuf.get(p).toInt() and 0xFF
                        val lo = hmBuf.get(p + 1).toInt() and 0xFF
                        zVal = decodeHeight16(hi, lo, zBottom, zSpan)
                        val diff = zTop - zVal
                        if (diff > 1e-4) removedVol += diff * cellArea
                        if (zVal < minZ) minZ = zVal
                    }
                    heights[ix * ny + iy] = if (bFlag == 0) zTopF else zVal.toFloat()
                }
            }

            return BatchResult(
                collisions = collisions,
                heights = heights,
                removedVolume = removedVol,
                minZ = minZ
            )
        } catch (_: Throwable) {
            return null
        } finally {
            try {
                if (cutProgram != 0) GLES20.glDeleteProgram(cutProgram)
                if (colProgram != 0) GLES20.glDeleteProgram(colProgram)
                if (heightFbo != 0) GLES20.glDeleteFramebuffers(1, intArrayOf(heightFbo), 0)
                if (colFbo != 0) GLES20.glDeleteFramebuffers(1, intArrayOf(colFbo), 0)
                if (heightTex != 0) GLES20.glDeleteTextures(1, intArrayOf(heightTex), 0)
                if (colTex != 0) GLES20.glDeleteTextures(1, intArrayOf(colTex), 0)
                if (depthRb != 0) GLES20.glDeleteRenderbuffers(1, intArrayOf(depthRb), 0)
            } catch (_: Throwable) { }
            try {
                val d = display
                if (d != null && d != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(d, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    val s = surface
                    if (s != null && s != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(d, s)
                    val c = context
                    if (c != null && c != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(d, c)
                    EGL14.eglTerminate(d)
                }
            } catch (_: Throwable) { }
        }
    }

    private fun chooseEglConfig(display: EGLDisplay): EGLConfig? {
        for (depthBits in intArrayOf(24, 16)) {
            val attribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, depthBits,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            if (EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, num, 0) && num[0] > 0) {
                return configs[0]
            }
        }
        return null
    }

    private fun createRgbaTexture(w: Int, h: Int): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val tex = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        return tex
    }

    private fun createProgram(vsSource: String, fsSource: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSource)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSource)
        if (vs == 0 || fs == 0) return 0
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vs)
        GLES20.glAttachShader(program, fs)
        GLES20.glLinkProgram(program)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        return if (status[0] != 0) program else {
            GLES20.glDeleteProgram(program)
            0
        }
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            android.util.Log.e("CncGpuEngine", "Shader error: ${GLES20.glGetShaderInfoLog(shader)}")
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private const val CUT_VS = """
        uniform vec4 uStockBounds;
        uniform float uNdcZ;
        attribute vec2 aWorldPos;
        varying vec2 vWorldPos;
        void main() {
            vWorldPos = aWorldPos;
            vec2 uv = (aWorldPos - uStockBounds.xy) * uStockBounds.zw;
            gl_Position = vec4(uv * 2.0 - 1.0, uNdcZ, 1.0);
        }
    """

    private const val CUT_FS = """
        #ifdef GL_FRAGMENT_PRECISION_HIGH
        precision highp float;
        #else
        precision mediump float;
        #endif
        uniform vec2 uSegA;
        uniform vec2 uSegB;
        uniform float uRadius;
        uniform vec4 uColor;
        varying vec2 vWorldPos;
        void main() {
            vec2 pa = vWorldPos - uSegA;
            vec2 ba = uSegB - uSegA;
            float len2 = dot(ba, ba);
            float t = (len2 > 1e-8) ? clamp(dot(pa, ba) / len2, 0.0, 1.0) : 0.0;
            vec2 diff = pa - ba * t;
            if (dot(diff, diff) > uRadius * uRadius) {
                discard;
            }
            gl_FragColor = uColor;
        }
    """

    private const val COL_VS = """
        attribute vec2 aTargetNdc;
        attribute vec3 aWorldPt;
        attribute float aRadius;
        varying vec3 vWorldPt;
        varying float vRadius;
        void main() {
            vWorldPt = aWorldPt;
            vRadius = aRadius;
            gl_Position = vec4(aTargetNdc, 0.0, 1.0);
            gl_PointSize = 1.0;
        }
    """

    // Checks a 5x5 circular kernel across the tool disc directly in VRAM against the live heightmap
    private const val COL_FS = """
        #ifdef GL_FRAGMENT_PRECISION_HIGH
        precision highp float;
        #else
        precision mediump float;
        #endif
        uniform sampler2D uHeightTex;
        uniform vec4 uStockBounds;
        uniform float uEps;
        varying vec3 vWorldPt;
        varying float vRadius;
        void main() {
            float targetH = vWorldPt.z;
            if (targetH >= 1.0 - uEps) {
                discard;
            }
            float hit = 0.0;
            for (int ix = -2; ix <= 2; ix++) {
                float fx = float(ix) * 0.5;
                for (int iy = -2; iy <= 2; iy++) {
                    float fy = float(iy) * 0.5;
                    if (fx * fx + fy * fy > 1.01) continue;
                    vec2 sampleWorld = vWorldPt.xy + vec2(fx, fy) * vRadius;
                    vec2 uv = (sampleWorld - uStockBounds.xy) * uStockBounds.zw;
                    if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) continue;
                    vec4 texel = texture2D(uHeightTex, uv);
                    float h = (texel.b < 0.5)
                        ? 1.0
                        : (floor(texel.r * 255.0 + 0.5) * 256.0 + floor(texel.g * 255.0 + 0.5)) / 65535.0;
                    if (targetH < h - uEps) {
                        hit = 1.0;
                        break;
                    }
                }
                if (hit > 0.5) break;
            }
            if (hit < 0.5) discard;
            gl_FragColor = vec4(1.0, 0.0, 0.0, 1.0);
        }
    """
}
