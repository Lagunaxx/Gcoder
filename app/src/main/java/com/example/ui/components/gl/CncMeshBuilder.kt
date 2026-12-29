package com.example.ui.components.gl

import com.example.model.Segment
import com.example.model.Stock
import com.example.sim.HeightMap
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import kotlin.math.*

/** Interleaved lit surface vertex: pos(3) + normal(3) + color(3) = 9 floats (36 bytes). */
const val SURFACE_STRIDE_FLOATS = 9
const val SURFACE_STRIDE_BYTES = SURFACE_STRIDE_FLOATS * 4

/** Interleaved flat line vertex: pos(3) + color(3) = 6 floats (24 bytes). */
const val LINE_STRIDE_FLOATS = 6
const val LINE_STRIDE_BYTES = LINE_STRIDE_FLOATS * 4

/** Maximum vertices per indexed chunk so GL_UNSIGNED_SHORT indices stay valid on 100% of ES 2.0 GPUs. */
private const val MAX_CHUNK_VERTS = 65_000

class MeshChunk(
    val vertexBuffer: FloatBuffer,
    val vertexCount: Int,
    val triIndexBuffer: ShortBuffer,
    val triIndexCount: Int,
    val wireIndexBuffer: ShortBuffer?,
    val wireIndexCount: Int
)

class WorkpieceMesh(
    val chunks: List<MeshChunk>,
    val sideVertexBuffer: FloatBuffer,
    val sideVertexCount: Int,
    val heightMapRef: HeightMap,
    val heightMapVersion: Long,
    val hasWireframe: Boolean,
    val stockColorArgb: Int
) {
    val totalTriangles: Int
        get() = chunks.sumOf { it.triIndexCount / 3 } + sideVertexCount / 3
}

class ToolpathMesh(
    val vertexBuffer: FloatBuffer,
    val vertexCount: Int,
    /** stepEndVertex[i] is the exclusive end vertex index for segment i. */
    val stepEndVertex: IntArray,
    val segmentsRef: List<Segment>
)

class SimpleLineMesh(
    val vertexBuffer: FloatBuffer,
    val vertexCount: Int
)

class CutterMesh(
    val vertexBuffer: FloatBuffer,
    val vertexCount: Int
)

object CncMeshBuilder {

    private fun directFloatBuffer(floatCount: Int): FloatBuffer =
        ByteBuffer.allocateDirect(floatCount * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

    private fun directShortBuffer(shortCount: Int): ShortBuffer =
        ByteBuffer.allocateDirect(shortCount * 2)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()

    fun parseColorRgb(hex: String?, defaultRgb: Int): Int {
        if (hex.isNullOrBlank()) return defaultRgb
        return try {
            val clean = hex.removePrefix("#")
            val parsed = clean.toLong(16).toInt()
            if (clean.length == 6) (0xFF000000.toInt() or parsed) else parsed
        } catch (_: Exception) {
            defaultRgb
        }
    }

    private fun redF(argb: Int): Float = ((argb ushr 16) and 0xFF) / 255f
    private fun greenF(argb: Int): Float = ((argb ushr 8) and 0xFF) / 255f
    private fun blueF(argb: Int): Float = (argb and 0xFF) / 255f

    /**
     * Builds a watertight, smoothly lit GPU mesh (top surface chunks + edge side walls + bottom cap)
     * from [hm]. Runs safely on a background thread with zero OpenGL calls.
     */
    fun buildWorkpieceMesh(
        hm: HeightMap,
        stock: Stock,
        includeWireframe: Boolean
    ): WorkpieceMesh {
        val nx = hm.nx
        val ny = hm.ny
        val heights = hm.heights
        val xMin = hm.xMin.toFloat()
        val yMin = hm.yMin.toFloat()
        val w = hm.w.toFloat()
        val h = hm.h.toFloat()
        val zTop = hm.zTop.toFloat()
        val zBot = hm.zBottom.toFloat()
        val zSpan = max(0.1f, zTop - zBot)
        val invZSpan = 1f / zSpan

        val stepX = if (nx > 1) w / (nx - 1) else w
        val stepY = if (ny > 1) h / (ny - 1) else h
        val invStepX = if (stepX > 1e-6f) 1f / stepX else 0f
        val invStepY = if (stepY > 1e-6f) 1f / stepY else 0f

        val stockArgb = parseColorRgb(stock.color, 0xFF6B81B3.toInt())
        val baseR = redF(stockArgb)
        val baseG = greenF(stockArgb)
        val baseB = blueF(stockArgb)

        // Chunk heightmap along X rows so each chunk fits inside GL_UNSIGNED_SHORT (<= 65,000 verts)
        val maxRowsPerChunk = max(2, MAX_CHUNK_VERTS / ny)
        val chunks = mutableListOf<MeshChunk>()

        var rowStart = 0
        while (rowStart < nx - 1) {
            val rowEnd = min(nx - 1, rowStart + maxRowsPerChunk - 1)
            val rows = rowEnd - rowStart + 1
            val vertCount = rows * ny
            val quadCount = (rows - 1) * (ny - 1)

            val vBuf = directFloatBuffer(vertCount * SURFACE_STRIDE_FLOATS)
            val tBuf = directShortBuffer(quadCount * 6)
            val uncutWireStep = max(1, max(nx, ny) / 36)

            // Temporary wireframe collector only when WIREFRAME mode is active
            val wireList = if (includeWireframe) ShortArray(quadCount * 4) else null
            var wireWrite = 0

            val cutEps = 0.015f
            for (ix in rowStart..rowEnd) {
                val px = xMin + ix * stepX
                val ixL = if (ix > 0) ix - 1 else 0
                val ixR = if (ix < nx - 1) ix + 1 else nx - 1
                val scaleDx = invStepX / (ixR - ixL).coerceAtLeast(1)
                val rowOff = ix * ny
                val rowL = ixL * ny
                val rowR = ixR * ny

                for (iy in 0 until ny) {
                    val py = yMin + iy * stepY
                    val z = heights[rowOff + iy]

                    val iyD = if (iy > 0) iy - 1 else 0
                    val iyU = if (iy < ny - 1) iy + 1 else ny - 1
                    val scaleDy = invStepY / (iyU - iyD).coerceAtLeast(1)

                    val dzdx = (heights[rowR + iy] - heights[rowL + iy]) * scaleDx
                    val dzdy = (heights[rowOff + iyU] - heights[rowOff + iyD]) * scaleDy

                    var nrmX = -dzdx
                    var nrmY = -dzdy
                    var nrmZ = 1f
                    val invLen = 1f / sqrt(nrmX * nrmX + nrmY * nrmY + 1f)
                    nrmX *= invLen
                    nrmY *= invLen
                    nrmZ *= invLen

                    val cr: Float
                    val cg: Float
                    val cb: Float
                    if (z >= zTop - cutEps && nrmZ > 0.995f) {
                        // Raw uncut top stock surface
                        cr = baseR
                        cg = baseG
                        cb = baseB
                    } else {
                        // Machined aluminum/steel surface shaded by depth + wall slope
                        val depthFrac = ((zTop - z) * invZSpan).coerceIn(0f, 1f)
                        val slopeFactor = (1f - nrmZ).coerceIn(0f, 1f)
                        val floorR = 0.84f - depthFrac * 0.36f
                        val floorG = 0.88f - depthFrac * 0.28f
                        val floorB = 0.94f - depthFrac * 0.14f
                        // Slightly cooler cyan-steel contrast on steep vertical pocket walls
                        cr = floorR * (1f - slopeFactor * 0.28f) + 0.35f * (slopeFactor * 0.28f)
                        cg = floorG * (1f - slopeFactor * 0.16f) + 0.62f * (slopeFactor * 0.16f)
                        cb = floorB * (1f - slopeFactor * 0.05f) + 0.86f * (slopeFactor * 0.05f)
                    }

                    vBuf.put(px); vBuf.put(py); vBuf.put(z)
                    vBuf.put(nrmX); vBuf.put(nrmY); vBuf.put(nrmZ)
                    vBuf.put(cr); vBuf.put(cg); vBuf.put(cb)
                }
            }

            // Build triangle indices (CCW facing +Z) and optional clean wireframe indices
            for (r in 0 until rows - 1) {
                val ix = rowStart + r
                val row0 = r * ny
                val row1 = (r + 1) * ny
                val hmRow0 = ix * ny
                val hmRow1 = (ix + 1) * ny

                for (iy in 0 until ny - 1) {
                    val i00 = (row0 + iy).toShort()
                    val i10 = (row1 + iy).toShort()
                    val i11 = (row1 + iy + 1).toShort()
                    val i01 = (row0 + iy + 1).toShort()

                    // Split quad along shorter-delta diagonal for cleaner circular pockets & ramps
                    val z00 = heights[hmRow0 + iy]
                    val z10 = heights[hmRow1 + iy]
                    val z11 = heights[hmRow1 + iy + 1]
                    val z01 = heights[hmRow0 + iy + 1]

                    if (abs(z00 - z11) <= abs(z10 - z01)) {
                        tBuf.put(i00); tBuf.put(i10); tBuf.put(i11)
                        tBuf.put(i00); tBuf.put(i11); tBuf.put(i01)
                    } else {
                        tBuf.put(i00); tBuf.put(i10); tBuf.put(i01)
                        tBuf.put(i10); tBuf.put(i11); tBuf.put(i01)
                    }

                    if (wireList != null) {
                        val isCut = z00 < zTop - cutEps || z10 < zTop - cutEps ||
                            z11 < zTop - cutEps || z01 < zTop - cutEps
                        val drawH = isCut || (iy % uncutWireStep == 0)
                        val drawV = isCut || (ix % uncutWireStep == 0)
                        if (drawH) {
                            wireList[wireWrite++] = i00
                            wireList[wireWrite++] = i10
                        }
                        if (drawV) {
                            wireList[wireWrite++] = i00
                            wireList[wireWrite++] = i01
                        }
                    }
                }
            }

            vBuf.position(0)
            tBuf.position(0)

            val wBuf: ShortBuffer?
            if (wireList != null && wireWrite > 0) {
                wBuf = directShortBuffer(wireWrite)
                wBuf.put(wireList, 0, wireWrite)
                wBuf.position(0)
            } else {
                wBuf = null
            }

            chunks.add(
                MeshChunk(
                    vertexBuffer = vBuf,
                    vertexCount = vertCount,
                    triIndexBuffer = tBuf,
                    triIndexCount = quadCount * 6,
                    wireIndexBuffer = wBuf,
                    wireIndexCount = wireWrite
                )
            )

            if (rowEnd >= nx - 1) break
            rowStart = rowEnd
        }

        // Build solid vertical perimeter side walls + bottom face (6 verts per quad)
        val sideQuads = 2 * (nx - 1) + 2 * (ny - 1) + 1 // +1 bottom cap quad
        val sideVertCount = sideQuads * 6
        val sideBuf = directFloatBuffer(sideVertCount * SURFACE_STRIDE_FLOATS)
        val sideR = baseR * 0.72f
        val sideG = baseG * 0.74f
        val sideB = baseB * 0.80f

        fun emitSideQuad(
            ax: Float, ay: Float, azTop: Float,
            bx: Float, by: Float, bzTop: Float,
            nrmX: Float, nrmY: Float
        ) {
            fun v(x: Float, y: Float, z: Float) {
                sideBuf.put(x); sideBuf.put(y); sideBuf.put(z)
                sideBuf.put(nrmX); sideBuf.put(nrmY); sideBuf.put(0f)
                sideBuf.put(sideR); sideBuf.put(sideG); sideBuf.put(sideB)
            }
            v(ax, ay, zBot); v(bx, by, zBot); v(bx, by, bzTop)
            v(ax, ay, zBot); v(bx, by, bzTop); v(ax, ay, azTop)
        }

        // Front wall (y = yMin, normal = 0, -1, 0)
        for (ix in 0 until nx - 1) {
            emitSideQuad(
                xMin + ix * stepX, yMin, heights[ix * ny],
                xMin + (ix + 1) * stepX, yMin, heights[(ix + 1) * ny],
                0f, -1f
            )
        }
        // Back wall (y = yMin + h, normal = 0, +1, 0)
        val yMax = yMin + h
        for (ix in 0 until nx - 1) {
            emitSideQuad(
                xMin + (ix + 1) * stepX, yMax, heights[(ix + 1) * ny + (ny - 1)],
                xMin + ix * stepX, yMax, heights[ix * ny + (ny - 1)],
                0f, 1f
            )
        }
        // Left wall (x = xMin, normal = -1, 0, 0)
        for (iy in 0 until ny - 1) {
            emitSideQuad(
                xMin, yMin + (iy + 1) * stepY, heights[iy + 1],
                xMin, yMin + iy * stepY, heights[iy],
                -1f, 0f
            )
        }
        // Right wall (x = xMin + w, normal = +1, 0, 0)
        val xMax = xMin + w
        val lastRow = (nx - 1) * ny
        for (iy in 0 until ny - 1) {
            emitSideQuad(
                xMax, yMin + iy * stepY, heights[lastRow + iy],
                xMax, yMin + (iy + 1) * stepY, heights[lastRow + iy + 1],
                1f, 0f
            )
        }

        // Bottom cap (normal = 0, 0, -1)
        val botR = baseR * 0.45f
        val botG = baseG * 0.48f
        val botB = baseB * 0.56f
        fun botV(x: Float, y: Float) {
            sideBuf.put(x); sideBuf.put(y); sideBuf.put(zBot)
            sideBuf.put(0f); sideBuf.put(0f); sideBuf.put(-1f)
            sideBuf.put(botR); sideBuf.put(botG); sideBuf.put(botB)
        }
        botV(xMin, yMin); botV(xMin, yMax); botV(xMax, yMax)
        botV(xMin, yMin); botV(xMax, yMax); botV(xMax, yMin)
        sideBuf.position(0)

        return WorkpieceMesh(
            chunks = chunks,
            sideVertexBuffer = sideBuf,
            sideVertexCount = sideVertCount,
            heightMapRef = hm,
            heightMapVersion = hm.version,
            hasWireframe = includeWireframe,
            stockColorArgb = stockArgb
        )
    }

    /**
     * Builds a single GPU GL_LINES buffer for all toolpath segments with per-step vertex endpoints
     * so playback scrubbing only changes the draw count (zero buffer rebuild!).
     */
    fun buildToolpathMesh(segments: List<Segment>): ToolpathMesh {
        if (segments.isEmpty()) {
            return ToolpathMesh(directFloatBuffer(0), 0, IntArray(0), segments)
        }

        // Upper-bound capacity pass (no intermediate List<Float> boxing)
        var maxVerts = 0
        for (s in segments) {
            maxVerts += when {
                s.rapid -> {
                    val d = sqrt((s.x1 - s.x0).pow(2) + (s.y1 - s.y0).pow(2) + (s.z1 - s.z0).pow(2))
                    val dashes = (d / 3.0).toInt().coerceIn(1, 40)
                    dashes * 2
                }
                s.arc -> 24 * 2
                else -> 2
            }
            if (s.collision) maxVerts += 8 // collision cross marker
        }

        val floats = FloatArray(maxVerts * LINE_STRIDE_FLOATS)
        var write = 0
        var vertCount = 0
        val stepEnds = IntArray(segments.size)

        fun emitVertex(x: Double, y: Double, z: Double, r: Float, g: Float, b: Float) {
            if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return
            if (write + LINE_STRIDE_FLOATS > floats.size) return
            floats[write++] = x.toFloat()
            floats[write++] = y.toFloat()
            floats[write++] = z.toFloat()
            floats[write++] = r
            floats[write++] = g
            floats[write++] = b
            vertCount++
        }

        for (i in segments.indices) {
            val s = segments[i]
            val argb = if (s.collision) {
                0xFFEF4444.toInt()
            } else if (s.rapid) {
                0xFF38BDF8.toInt()
            } else {
                parseColorRgb(s.toolColor, 0xFF4ADE80.toInt())
            }
            val r = redF(argb)
            val g = greenF(argb)
            val b = blueF(argb)

            if (s.rapid) {
                val dx = s.x1 - s.x0
                val dy = s.y1 - s.y0
                val dz = s.z1 - s.z0
                val len = sqrt(dx * dx + dy * dy + dz * dz)
                if (len > 1e-4) {
                    val dashes = (len / 3.0).toInt().coerceIn(1, 40)
                    val inv = 1.0 / dashes
                    for (k in 0 until dashes) {
                        val t0 = k * inv
                        val t1 = (k + 0.55) * inv
                        emitVertex(s.x0 + dx * t0, s.y0 + dy * t0, s.z0 + dz * t0, r, g, b)
                        emitVertex(s.x0 + dx * t1, s.y0 + dy * t1, s.z0 + dz * t1, r, g, b)
                    }
                }
            } else if (s.arc) {
                val rad = hypot(s.x0 - s.cx, s.y0 - s.cy)
                if (rad > 1e-4 && rad.isFinite()) {
                    val a0 = atan2(s.y0 - s.cy, s.x0 - s.cx)
                    var a1 = atan2(s.y1 - s.cy, s.x1 - s.cx)
                    var da = a1 - a0
                    if (s.cw) {
                        while (da > 0) da -= 2.0 * Math.PI
                    } else {
                        while (da < 0) da += 2.0 * Math.PI
                    }
                    if (abs(da) < 1e-6) {
                        da = if (s.cw) -2.0 * Math.PI else 2.0 * Math.PI
                    }
                    val n = 24
                    var px = s.x0; var py = s.y0; var pz = s.z0
                    for (k in 1..n) {
                        val t = k.toDouble() / n
                        val a = a0 + da * t
                        val cx = s.cx + rad * cos(a)
                        val cy = s.cy + rad * sin(a)
                        val cz = s.z0 + (s.z1 - s.z0) * t
                        emitVertex(px, py, pz, r, g, b)
                        emitVertex(cx, cy, cz, r, g, b)
                        px = cx; py = cy; pz = cz
                    }
                }
            } else {
                emitVertex(s.x0, s.y0, s.z0, r, g, b)
                emitVertex(s.x1, s.y1, s.z1, r, g, b)
            }

            if (s.collision) {
                val m = 2.2
                emitVertex(s.x1 - m, s.y1, s.z1, 1f, 0.25f, 0.25f)
                emitVertex(s.x1 + m, s.y1, s.z1, 1f, 0.25f, 0.25f)
                emitVertex(s.x1, s.y1 - m, s.z1, 1f, 0.25f, 0.25f)
                emitVertex(s.x1, s.y1 + m, s.z1, 1f, 0.25f, 0.25f)
                emitVertex(s.x1, s.y1, s.z1 - m, 1f, 0.25f, 0.25f)
                emitVertex(s.x1, s.y1, s.z1 + m, 1f, 0.25f, 0.25f)
            }

            stepEnds[i] = vertCount
        }

        val buf = directFloatBuffer(write)
        buf.put(floats, 0, write)
        buf.position(0)
        return ToolpathMesh(buf, vertCount, stepEnds, segments)
    }

    /** Builds background reference grid under the workpiece. */
    fun buildGridMesh(minX: Float, maxX: Float, minY: Float, maxY: Float, z: Float): SimpleLineMesh {
        val span = max(maxX - minX, maxY - minY).coerceAtLeast(20f)
        val step = max(10f, ceil(span / 10f / 5f) * 5f)
        val xStart = floor(minX / step) * step - step
        val xEnd = ceil(maxX / step) * step + step
        val yStart = floor(minY / step) * step - step
        val yEnd = ceil(maxY / step) * step + step

        val verts = mutableListOf<Float>()
        fun line(x0: Float, y0: Float, x1: Float, y1: Float, major: Boolean) {
            val r = if (major) 0.26f else 0.16f
            val g = if (major) 0.34f else 0.22f
            val b = if (major) 0.45f else 0.30f
            verts.add(x0); verts.add(y0); verts.add(z); verts.add(r); verts.add(g); verts.add(b)
            verts.add(x1); verts.add(y1); verts.add(z); verts.add(r); verts.add(g); verts.add(b)
        }

        var cx = xStart
        while (cx <= xEnd + 0.01f) {
            line(cx, yStart, cx, yEnd, abs(cx % (step * 2f)) < 0.01f)
            cx += step
        }
        var cy = yStart
        while (cy <= yEnd + 0.01f) {
            line(xStart, cy, xEnd, cy, abs(cy % (step * 2f)) < 0.01f)
            cy += step
        }

        val buf = directFloatBuffer(verts.size)
        for (f in verts) buf.put(f)
        buf.position(0)
        return SimpleLineMesh(buf, verts.size / LINE_STRIDE_FLOATS)
    }

    /** Builds crisp stock wireframe bounding box edges. */
    fun buildStockOutlineMesh(stock: Stock): SimpleLineMesh {
        val x0 = stock.px.toFloat()
        val y0 = stock.py.toFloat()
        val z0 = (stock.pz - stock.z).toFloat()
        val x1 = (stock.px + stock.x).toFloat()
        val y1 = (stock.py + stock.y).toFloat()
        val z1 = stock.pz.toFloat()
        val r = 0.56f; val g = 0.65f; val b = 0.78f
        val pts = arrayOf(
            floatArrayOf(x0, y0, z0), floatArrayOf(x1, y0, z0),
            floatArrayOf(x1, y1, z0), floatArrayOf(x0, y1, z0),
            floatArrayOf(x0, y0, z1), floatArrayOf(x1, y0, z1),
            floatArrayOf(x1, y1, z1), floatArrayOf(x0, y1, z1)
        )
        val edges = arrayOf(
            0 to 1, 1 to 2, 2 to 3, 3 to 0,
            4 to 5, 5 to 6, 6 to 7, 7 to 4,
            0 to 4, 1 to 5, 2 to 6, 3 to 7
        )
        val buf = directFloatBuffer(edges.size * 2 * LINE_STRIDE_FLOATS)
        for ((a, bIdx) in edges) {
            val pa = pts[a]; val pb = pts[bIdx]
            buf.put(pa[0]); buf.put(pa[1]); buf.put(pa[2]); buf.put(r); buf.put(g); buf.put(b)
            buf.put(pb[0]); buf.put(pb[1]); buf.put(pb[2]); buf.put(r); buf.put(g); buf.put(b)
        }
        buf.position(0)
        return SimpleLineMesh(buf, edges.size * 2)
    }

    /** Builds origin X (red), Y (green), Z (blue) coordinate axes lines. */
    fun buildAxesMesh(axisLen: Float): SimpleLineMesh {
        val len = axisLen.coerceAtLeast(15f)
        val buf = directFloatBuffer(6 * LINE_STRIDE_FLOATS)
        // X red
        buf.put(0f); buf.put(0f); buf.put(0.05f); buf.put(0.94f); buf.put(0.27f); buf.put(0.27f)
        buf.put(len); buf.put(0f); buf.put(0.05f); buf.put(0.94f); buf.put(0.27f); buf.put(0.27f)
        // Y green
        buf.put(0f); buf.put(0f); buf.put(0.05f); buf.put(0.13f); buf.put(0.77f); buf.put(0.37f)
        buf.put(0f); buf.put(len); buf.put(0.05f); buf.put(0.13f); buf.put(0.77f); buf.put(0.37f)
        // Z blue
        buf.put(0f); buf.put(0f); buf.put(0f); buf.put(0.23f); buf.put(0.51f); buf.put(0.96f)
        buf.put(0f); buf.put(0f); buf.put(len); buf.put(0.23f); buf.put(0.51f); buf.put(0.96f)
        buf.position(0)
        return SimpleLineMesh(buf, 6)
    }

    /**
     * Builds a unit-radius (r = 1.0) 3D cylindrical endmill cutter with bottom disc at z = 0,
     * cutting flutes up to z = 1, and collet holder collar above. Scaled per active tool via shader matrix.
     */
    fun buildCutterMesh(segments: Int = 20): CutterMesh {
        // Each segment: side quad (2 tris = 6 verts) + bottom cap tri (3 verts) + collar quad (6 verts) + collar top (3 verts) = 18 verts
        val vertCount = segments * 18
        val buf = directFloatBuffer(vertCount * SURFACE_STRIDE_FLOATS)
        val bodyR = 0.98f; val bodyG = 0.78f; val bodyB = 0.22f
        val collarR = 0.62f; val collarG = 0.68f; val collarB = 0.78f

        fun v(x: Float, y: Float, z: Float, nx: Float, ny: Float, nz: Float, r: Float, g: Float, b: Float) {
            buf.put(x); buf.put(y); buf.put(z)
            buf.put(nx); buf.put(ny); buf.put(nz)
            buf.put(r); buf.put(g); buf.put(b)
        }

        val step = (2.0 * Math.PI / segments)
        for (i in 0 until segments) {
            val a0 = i * step
            val a1 = (i + 1) * step
            val c0 = cos(a0).toFloat(); val s0 = sin(a0).toFloat()
            val c1 = cos(a1).toFloat(); val s1 = sin(a1).toFloat()

            // Flute cylinder body (z = 0..1)
            v(c0, s0, 0f, c0, s0, 0f, bodyR, bodyG, bodyB)
            v(c1, s1, 0f, c1, s1, 0f, bodyR, bodyG, bodyB)
            v(c1, s1, 1f, c1, s1, 0f, bodyR, bodyG, bodyB)
            v(c0, s0, 0f, c0, s0, 0f, bodyR, bodyG, bodyB)
            v(c1, s1, 1f, c1, s1, 0f, bodyR, bodyG, bodyB)
            v(c0, s0, 1f, c0, s0, 0f, bodyR, bodyG, bodyB)

            // Bottom cutting disc (z = 0)
            v(0f, 0f, 0f, 0f, 0f, -1f, 1f, 0.88f, 0.35f)
            v(c1, s1, 0f, 0f, 0f, -1f, bodyR, bodyG, bodyB)
            v(c0, s0, 0f, 0f, 0f, -1f, bodyR, bodyG, bodyB)

            // Upper collet holder (wider radius 1.4, z = 1..1.55)
            val cr = 1.4f
            v(c0 * cr, s0 * cr, 1f, c0, s0, 0f, collarR, collarG, collarB)
            v(c1 * cr, s1 * cr, 1f, c1, s1, 0f, collarR, collarG, collarB)
            v(c1 * cr, s1 * cr, 1.55f, c1, s1, 0f, collarR, collarG, collarB)
            v(c0 * cr, s0 * cr, 1f, c0, s0, 0f, collarR, collarG, collarB)
            v(c1 * cr, s1 * cr, 1.55f, c1, s1, 0f, collarR, collarG, collarB)
            v(c0 * cr, s0 * cr, 1.55f, c0, s0, 0f, collarR, collarG, collarB)

            // Collar top cap
            v(0f, 0f, 1.55f, 0f, 0f, 1f, collarR, collarG, collarB)
            v(c0 * cr, s0 * cr, 1.55f, 0f, 0f, 1f, collarR, collarG, collarB)
            v(c1 * cr, s1 * cr, 1.55f, 0f, 0f, 1f, collarR, collarG, collarB)
        }

        buf.position(0)
        return CutterMesh(buf, vertCount)
    }
}
