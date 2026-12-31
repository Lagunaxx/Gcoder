package com.example.ui.components

import com.example.ui.components.gl.CncGLTextureView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.model.Bounds3D
import com.example.model.Segment
import com.example.model.ShadingMode
import com.example.model.Stock
import com.example.sim.HeightMap
import com.example.ui.components.gl.CncGLRenderer
import com.example.ui.components.gl.CncMeshBuilder
import com.example.ui.components.gl.CncPlaybackBridge
import com.example.ui.components.gl.CutterPose
import com.example.ui.components.gl.LiveCutterHud
import com.example.ui.components.gl.WorkpieceMesh
import com.example.ui.components.gl.WorkpiecePatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.*

class Camera3DState {
    var azimuth by mutableFloatStateOf(-35f)
    var elevation by mutableFloatStateOf(32f)
    var zoom by mutableFloatStateOf(1.0f)
    var panX by mutableFloatStateOf(0f)
    var panY by mutableFloatStateOf(0f)

    fun setTop() {
        azimuth = 0f
        elevation = 89.9f
        panX = 0f
        panY = 0f
    }

    fun setFront() {
        azimuth = 0f
        elevation = 0f
        panX = 0f
        panY = 0f
    }

    fun setIsometric() {
        azimuth = -35f
        elevation = 32f
        panX = 0f
        panY = 0f
    }

    fun reset() {
        setIsometric()
        zoom = 1.0f
        panX = 0f
        panY = 0f
    }
}

@Composable
fun rememberCamera3DState(): Camera3DState {
    return remember { Camera3DState() }
}

/**
 * Hardware-accelerated OpenGL ES 2.0 3D CNC viewport.
 * Keeps camera interaction, mesh building, and heightmap updates strictly non-blocking so even
 * high-density 150x150mm @ 0.5mm (300x300 = ~180k triangles) renders smoothly at 60 FPS.
 */
@Composable
fun Touch3DView(
    segments: List<Segment>,
    stock: Stock?,
    bounds: Bounds3D,
    heightMap: HeightMap?,
    currentStepIndex: Int,
    currentStepT: Double = 1.0,
    liveCutterHud: LiveCutterHud? = null,
    playbackBridge: CncPlaybackBridge? = null,
    isPlaying: Boolean = false,
    gridSizeMm: Double = 1.5,
    cameraState: Camera3DState = rememberCamera3DState(),
    showToolpath: Boolean = true,
    showMaterial: Boolean = true,
    shadingMode: ShadingMode = ShadingMode.SOLID,
    transparency: Float = 0.45f,
    onToggleToolpath: (Boolean) -> Unit = {},
    onToggleMaterial: (Boolean) -> Unit = {},
    onChangeShadingMode: (ShadingMode) -> Unit = {},
    onChangeTransparency: (Float) -> Unit = {},
    onChangeGridSize: (Double) -> Unit = {},
    onOpenGridDialog: (() -> Unit)? = null,
    usedGpu: Boolean = false,
    computeTimeMs: Long = 0L,
    modifier: Modifier = Modifier
) {
    val textMeasurer = rememberTextMeasurer()
    var showQuickSettings by remember { mutableStateOf(false) }
    var showInternalGridDialog by remember { mutableStateOf(false) }
    var isBuildingMesh by remember { mutableStateOf(false) }

    val renderer = remember { CncGLRenderer() }
    var glView by remember { mutableStateOf<CncGLTextureView?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current

    // Properly tie GL TextureView lifecycle to host Activity/Fragment lifecycle
    DisposableEffect(lifecycleOwner, glView) {
        val view = glView
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> view?.onResume()
                Lifecycle.Event.ON_PAUSE -> view?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            view?.onPause()
        }
    }

    // Compute scene bounds matching stock or toolpath extents
    val effectiveBounds = remember(stock, bounds) {
        if (stock != null && stock.visible) {
            Bounds3D(
                minX = min(stock.px, bounds.minX),
                maxX = max(stock.px + stock.x, bounds.maxX),
                minY = min(stock.py, bounds.minY),
                maxY = max(stock.py + stock.y, bounds.maxY),
                minZ = min(stock.pz - stock.z, bounds.minZ),
                maxZ = max(stock.pz, bounds.maxZ)
            )
        } else {
            bounds
        }
    }

    // Attach zero-recomposition live playback bridge directly to the GL renderer
    DisposableEffect(playbackBridge, renderer, glView) {
        val bridge = playbackBridge
        if (bridge != null) {
            val l = object : CncPlaybackBridge.Listener {
                override fun onBaseWorkpiece(mesh: WorkpieceMesh, pose: CutterPose) {
                    renderer.submitWorkpieceAndCutter(mesh, pose)
                    glView?.requestRender()
                }

                override fun onPatchAndCutter(patch: WorkpiecePatch?, pose: CutterPose) {
                    renderer.submitWorkpiecePatchAndCutter(patch, pose)
                    glView?.requestRender()
                }

                override fun onCutterOnly(pose: CutterPose) {
                    renderer.submitCutterPose(pose)
                    glView?.requestRender()
                }
            }
            bridge.listener = l
            onDispose {
                if (bridge.listener === l) bridge.listener = null
            }
        } else {
            onDispose {}
        }
    }

    // Push lightweight camera & display uniforms straight to renderer synchronously
    val activeLimit = if (segments.isNotEmpty() && currentStepIndex in segments.indices) {
        currentStepIndex
    } else {
        (segments.size - 1).coerceAtLeast(0)
    }
    val activeSeg = segments.getOrNull(activeLimit)

    val latestState by rememberUpdatedState(
        Triple(effectiveBounds, activeLimit, activeSeg)
    )
    val latestStepT by rememberUpdatedState(currentStepT)
    val latestIsPlaying by rememberUpdatedState(isPlaying)
    val latestShowToolpath by rememberUpdatedState(showToolpath)
    val latestShowMaterial by rememberUpdatedState(showMaterial)
    val latestShadingMode by rememberUpdatedState(shadingMode)
    val latestTransparency by rememberUpdatedState(transparency)

    fun syncRendererAndRender(view: CncGLTextureView? = glView) {
        val (curBounds, curLimit, curSeg) = latestState
        val curShowToolpath = latestShowToolpath
        renderer.azimuth = cameraState.azimuth
        renderer.elevation = cameraState.elevation
        renderer.zoom = cameraState.zoom
        renderer.panX = cameraState.panX
        renderer.panY = cameraState.panY
        renderer.showToolpath = curShowToolpath
        renderer.showMaterial = latestShowMaterial
        renderer.shadingMode = latestShadingMode
        renderer.transparency = latestTransparency
        renderer.sceneBounds = curBounds

        val bridgeDriving = (playbackBridge?.isDrivingWorkpiece == true)
        if (!latestIsPlaying && !bridgeDriving) {
            renderer.activeStepIndex = curLimit
            renderer.activeStepT = latestStepT.toFloat().coerceIn(0f, 1f)
            if (curSeg != null && curShowToolpath) {
                val (px, py, pz) = curSeg.pointAt(latestStepT)
                renderer.hasCutter = true
                renderer.cutterX = px.toFloat()
                renderer.cutterY = py.toFloat()
                renderer.cutterZ = pz.toFloat()
                renderer.cutterRadius = (curSeg.toolD * 0.5).toFloat().coerceAtLeast(0.4f)
                renderer.cutterHeight = 12f
            } else {
                renderer.hasCutter = false
            }
        } else if (!curShowToolpath) {
            renderer.hasCutter = false
        }
        view?.requestRender()
    }

    SideEffect {
        syncRendererAndRender()
    }

    // Observe camera changes from any source (gestures, buttons, presets) and redraw immediately
    LaunchedEffect(cameraState, glView) {
        snapshotFlow {
            listOf(
                cameraState.azimuth,
                cameraState.elevation,
                cameraState.zoom,
                cameraState.panX,
                cameraState.panY
            )
        }.collect {
            syncRendererAndRender()
        }
    }

    // Observe playback step and display setting changes and redraw immediately
    LaunchedEffect(activeLimit, activeSeg, currentStepT, isPlaying, effectiveBounds, showToolpath, showMaterial, shadingMode, transparency, glView) {
        syncRendererAndRender()
    }

    // Rebuild environment lines (grid, axes, stock outline) on background thread when bounds/stock change
    LaunchedEffect(stock, effectiveBounds) {
        val env = withContext(Dispatchers.Default) {
            val minX = (stock?.px ?: effectiveBounds.minX).toFloat()
            val maxX = ((stock?.px?.plus(stock.x)) ?: effectiveBounds.maxX).toFloat()
            val minY = (stock?.py ?: effectiveBounds.minY).toFloat()
            val maxY = ((stock?.py?.plus(stock.y)) ?: effectiveBounds.maxY).toFloat()
            val minZ = ((stock?.pz?.minus(stock.z)) ?: effectiveBounds.minZ).toFloat()
            val maxDim = maxOf(
                abs(maxX - minX),
                abs(maxY - minY),
                20f
            )
            val grid = CncMeshBuilder.buildGridMesh(minX, maxX, minY, maxY, minZ)
            val outline = if (stock != null && stock.visible) CncMeshBuilder.buildStockOutlineMesh(stock) else null
            val axes = CncMeshBuilder.buildAxesMesh((maxDim * 0.25f).coerceAtLeast(15f))
            Triple(grid, outline, axes)
        }
        renderer.submitEnvironment(env.first, env.second, env.third)
        syncRendererAndRender()
    }

    // Rebuild GPU toolpath line buffer only when segments list changes (scrubbing is instant!)
    LaunchedEffect(segments) {
        val tpMesh = withContext(Dispatchers.Default) {
            if (segments.isEmpty()) null else CncMeshBuilder.buildToolpathMesh(segments)
        }
        renderer.submitToolpath(tpMesh)
        syncRendererAndRender()
    }

    // Conflated non-cancelling mesh builder: rapid playback updates NEVER starve mesh uploads!
    val needWireframe = (shadingMode == ShadingMode.WIREFRAME)
    val latestHeightMap by rememberUpdatedState(heightMap)
    val latestStock by rememberUpdatedState(stock)
    val latestNeedWireframe by rememberUpdatedState(needWireframe)
    val hmVersion = heightMap?.version ?: -1L
    val latestHmVersion by rememberUpdatedState(hmVersion)

    var lastBuiltKey by remember { mutableStateOf<Triple<Long, Stock?, Boolean>?>(null) }
    var lastBuiltHmRef by remember { mutableStateOf<HeightMap?>(null) }
    val meshChannel = remember { kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED) }
    LaunchedEffect(heightMap, hmVersion, stock, needWireframe) {
        meshChannel.trySend(Unit)
    }
    LaunchedEffect(meshChannel) {
        for (ignored in meshChannel) {
            // Skip full workpiece rebuild while live dirty-patch playback is owning the VBOs
            if (playbackBridge?.isDrivingWorkpiece == true) continue
            val hm = latestHeightMap
            val ver = latestHmVersion
            val st = latestStock
            val wire = latestNeedWireframe
            val key = Triple(ver, st, wire)
            if (hm === lastBuiltHmRef && key == lastBuiltKey) continue
            lastBuiltHmRef = hm
            lastBuiltKey = key
            if (hm == null || st == null || !st.visible) {
                renderer.submitWorkpiece(null)
                syncRendererAndRender()
                continue
            }
            isBuildingMesh = true
            try {
                val mesh = withContext(Dispatchers.Default) {
                    CncMeshBuilder.buildWorkpieceMesh(
                        hm = hm,
                        stock = st,
                        includeWireframe = wire
                    )
                }
                if (playbackBridge?.isDrivingWorkpiece != true) {
                    renderer.submitWorkpiece(mesh)
                    syncRendererAndRender()
                }
            } finally {
                isBuildingMesh = false
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF0F172A))
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    var prevCentroid: Offset? = null
                    var prevSpread: Float? = null
                    var prevCount = 0
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        val count = pressed.size
                        if (count == 0) {
                            prevCentroid = null
                            prevSpread = null
                            prevCount = 0
                            continue
                        }
                        if (count == 1) {
                            val p = pressed[0]
                            if (prevCount == 1 && p.position != p.previousPosition) {
                                val dx = p.position.x - p.previousPosition.x
                                val dy = p.position.y - p.previousPosition.y
                                var newAz = (cameraState.azimuth + dx * 0.5f) % 360f
                                if (newAz < -180f) newAz += 360f
                                if (newAz > 180f) newAz -= 360f
                                cameraState.azimuth = newAz
                                cameraState.elevation = (cameraState.elevation - dy * 0.4f).coerceIn(-89.9f, 89.9f)
                                p.consume()
                                syncRendererAndRender()
                            }
                            prevCentroid = p.position
                            prevSpread = null
                            prevCount = 1
                        } else {
                            // 2+ fingers: simultaneous pinch-zoom and workpiece pan
                            var cx = 0f
                            var cy = 0f
                            for (c in pressed) {
                                cx += c.position.x
                                cy += c.position.y
                            }
                            val centroid = Offset(cx / count, cy / count)
                            var spreadSum = 0f
                            for (c in pressed) {
                                spreadSum += hypot(c.position.x - centroid.x, c.position.y - centroid.y)
                            }
                            val spread = spreadSum / count
                            if (prevCount >= 2 && prevCentroid != null) {
                                val panDx = centroid.x - prevCentroid.x
                                val panDy = centroid.y - prevCentroid.y
                                if (panDx.isFinite() && panDy.isFinite()) {
                                    cameraState.panX = (cameraState.panX + panDx).coerceIn(-2500f, 2500f)
                                    cameraState.panY = (cameraState.panY + panDy).coerceIn(-2500f, 2500f)
                                }
                                if (prevSpread != null && prevSpread > 5f && spread > 5f) {
                                    val factor = spread / prevSpread
                                    if (factor.isFinite() && factor > 0f) {
                                        cameraState.zoom = (cameraState.zoom * factor).coerceIn(0.2f, 12.0f)
                                    }
                                }
                                pressed.forEach { it.consume() }
                                syncRendererAndRender()
                            }
                            prevCentroid = centroid
                            prevSpread = spread
                            prevCount = count
                        }
                    }
                }
            }
    ) {
        // Hardware-accelerated OpenGL ES 2.0 TextureView (composites seamlessly with Compose resizes)
        AndroidView(
            factory = { context ->
                CncGLTextureView(context, renderer).also {
                    glView = it
                }
            },
            update = { view ->
                glView = view
                syncRendererAndRender(view)
            },
            modifier = Modifier.fillMaxSize()
        )

        // Lightweight corner Orientation Triad with crisp X/Y/Z labels synced with GL camera
        Canvas(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(10.dp)
                .size(64.dp)
        ) {
            val origin = Offset(size.width * 0.5f, size.height * 0.5f)
            val len = size.minDimension * 0.36f
            val azRad = Math.toRadians(cameraState.azimuth.toDouble())
            val tiltRad = Math.toRadians(-(90.0 - cameraState.elevation.toDouble()))
            val cosAz = cos(azRad).toFloat(); val sinAz = sin(azRad).toFloat()
            val cosTilt = cos(tiltRad).toFloat(); val sinTilt = sin(tiltRad).toFloat()

            fun projAxis(x: Float, y: Float, z: Float): Offset {
                val rx = x * cosAz - y * sinAz
                val ry = x * sinAz + y * cosAz
                val rz = z
                val sx = rx
                val sy = ry * cosTilt - rz * sinTilt
                return Offset(origin.x + sx * len, origin.y - sy * len)
            }

            val px = projAxis(1f, 0f, 0f)
            val py = projAxis(0f, 1f, 0f)
            val pz = projAxis(0f, 0f, 1f)
            drawLine(Color(0xFFEF4444), origin, px, strokeWidth = 3f)
            drawLine(Color(0xFF22C55E), origin, py, strokeWidth = 3f)
            drawLine(Color(0xFF3B82F6), origin, pz, strokeWidth = 3f)
            drawText(textMeasurer, "X", px + Offset(2f, -7f), style = TextStyle(color = Color(0xFFEF4444), fontSize = 9.sp, fontWeight = FontWeight.Bold))
            drawText(textMeasurer, "Y", py + Offset(2f, -7f), style = TextStyle(color = Color(0xFF22C55E), fontSize = 9.sp, fontWeight = FontWeight.Bold))
            drawText(textMeasurer, "Z", pz + Offset(2f, -7f), style = TextStyle(color = Color(0xFF3B82F6), fontSize = 9.sp, fontWeight = FontWeight.Bold))
        }

        // Top Toolbar Overlay (Full Touch Control: Shading, Material, Grid, Transparency)
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            shape = RoundedCornerShape(12.dp),
            color = Color(0xDD1E293B),
            tonalElevation = 6.dp
        ) {
            Column(modifier = Modifier.padding(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(
                            selected = showToolpath,
                            onClick = { onToggleToolpath(!showToolpath) },
                            label = { Text("Путь", fontSize = 11.sp) },
                            leadingIcon = {
                                Icon(Icons.Default.Timeline, contentDescription = null, modifier = Modifier.size(14.dp))
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Color(0xFF0284C7),
                                selectedLabelColor = Color.White
                            ),
                            modifier = Modifier.height(32.dp)
                        )

                        Spacer(modifier = Modifier.width(6.dp))

                        FilterChip(
                            selected = showMaterial,
                            onClick = { onToggleMaterial(!showMaterial) },
                            label = { Text("Фрезерование", fontSize = 11.sp) },
                            leadingIcon = {
                                Icon(Icons.Default.Layers, contentDescription = null, modifier = Modifier.size(14.dp))
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Color(0xFF059669),
                                selectedLabelColor = Color.White
                            ),
                            modifier = Modifier.height(32.dp)
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { showQuickSettings = !showQuickSettings },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                Icons.Default.Tune,
                                contentDescription = "Настройка вида",
                                tint = if (showQuickSettings) Color(0xFF38BDF8) else Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        IconButton(
                            onClick = {
                                cameraState.setTop()
                                syncRendererAndRender()
                            },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Text("XY", color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold, fontSize = 11.sp)
                        }
                        IconButton(
                            onClick = {
                                cameraState.setIsometric()
                                syncRendererAndRender()
                            },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(Icons.Default.ViewInAr, contentDescription = "3D", tint = Color.White, modifier = Modifier.size(18.dp))
                        }
                        IconButton(
                            onClick = {
                                cameraState.reset()
                                syncRendererAndRender()
                            },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(Icons.Default.CenterFocusStrong, contentDescription = "Сброс", tint = Color.White, modifier = Modifier.size(18.dp))
                        }
                    }
                }

                if (showQuickSettings) {
                    Spacer(modifier = Modifier.height(6.dp))
                    HorizontalDivider(color = Color(0xFF334155), thickness = 1.dp)
                    Spacer(modifier = Modifier.height(6.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Режим:", color = Color(0xFF94A3B8), fontSize = 11.sp)
                            Spacer(modifier = Modifier.width(4.dp))

                            val modes = listOf(
                                Triple(ShadingMode.SOLID, "Сплошной", Icons.Default.Square),
                                Triple(ShadingMode.WIREFRAME, "Сетка", Icons.Default.GridOn),
                                Triple(ShadingMode.TRANSPARENT, "Прозр.", Icons.Default.Opacity)
                            )
                            for ((m, label, icon) in modes) {
                                val isSel = shadingMode == m
                                Box(
                                    modifier = Modifier
                                        .padding(horizontal = 2.dp)
                                        .background(
                                            if (isSel) Color(0xFF0284C7) else Color(0xFF0F172A),
                                            RoundedCornerShape(6.dp)
                                        )
                                        .clickable { onChangeShadingMode(m) }
                                        .padding(horizontal = 5.dp, vertical = 4.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(icon, contentDescription = null, tint = if (isSel) Color.White else Color(0xFF94A3B8), modifier = Modifier.size(11.dp))
                                        Spacer(modifier = Modifier.width(3.dp))
                                        Text(label, color = if (isSel) Color.White else Color(0xFF94A3B8), fontSize = 10.sp)
                                    }
                                }
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Прозр.: ${(transparency * 100).toInt()}%", color = Color(0xFFCBD5E1), fontSize = 10.sp)
                            Spacer(modifier = Modifier.width(2.dp))
                            Slider(
                                value = transparency,
                                onValueChange = onChangeTransparency,
                                valueRange = 0.15f..1.0f,
                                modifier = Modifier.width(80.dp),
                                colors = SliderDefaults.colors(
                                    thumbColor = Color(0xFF38BDF8),
                                    activeTrackColor = Color(0xFF0284C7)
                                )
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Ячейка сетки:", color = Color(0xFF94A3B8), fontSize = 11.sp)
                            Spacer(modifier = Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color(0xFF1E293B),
                                border = BorderStroke(1.dp, Color(0xFF38BDF8)),
                                modifier = Modifier.clickable {
                                    if (onOpenGridDialog != null) onOpenGridDialog() else showInternalGridDialog = true
                                }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Edit,
                                        contentDescription = "Ввести размер ячейки",
                                        tint = Color(0xFF38BDF8),
                                        modifier = Modifier.size(11.dp)
                                    )
                                    Spacer(modifier = Modifier.width(3.dp))
                                    val gridLabel = if (heightMap != null) {
                                        "%.2f мм (%d×%d)".format(gridSizeMm, heightMap.nx, heightMap.ny)
                                    } else {
                                        "%.2f мм".format(gridSizeMm)
                                    }
                                    Text(
                                        text = gridLabel,
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(26.dp)
                                    .background(Color(0xFF334155), RoundedCornerShape(4.dp))
                                    .clickable {
                                        val next = (gridSizeMm - 0.1).coerceIn(0.1, 20.0)
                                        onChangeGridSize(next)
                                    }
                            ) {
                                Text("-0.1", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(26.dp)
                                    .background(Color(0xFF334155), RoundedCornerShape(4.dp))
                                    .clickable {
                                        val next = (gridSizeMm + 0.1).coerceIn(0.1, 20.0)
                                        onChangeGridSize(next)
                                    }
                            ) {
                                Text("+0.1", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Button(
                                onClick = {
                                    if (onOpenGridDialog != null) onOpenGridDialog() else showInternalGridDialog = true
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier.height(26.dp)
                            ) {
                                Text("Ввести", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }

        // Coordinates & Mesh HUD at bottom-left
        Surface(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(8.dp),
            shape = RoundedCornerShape(8.dp),
            color = Color(0xB30F172A)
        ) {
            Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                if (liveCutterHud != null) {
                    val modeTag = when {
                        liveCutterHud.isRapid -> "G0"
                        liveCutterHud.isDrill -> "G81"
                        else -> "G1"
                    }
                    Text(
                        text = "X: %6.2f  Y: %6.2f  Z: %6.2f".format(liveCutterHud.x, liveCutterHud.y, liveCutterHud.z),
                        color = Color(0xFFF1F5F9),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    val meshTag = if (heightMap != null) {
                        val eng = if (usedGpu) "GPU" else "CPU"
                        " • $eng ${heightMap.nx}×${heightMap.ny}"
                    } else ""
                    Text(
                        text = "Фреза: D%.1f • %s F%.0f%s".format(
                            liveCutterHud.toolD,
                            modeTag,
                            liveCutterHud.feedMmPerMin,
                            meshTag
                        ),
                        color = if (liveCutterHud.isRapid) Color(0xFF38BDF8) else Color(0xFF4ADE80),
                        fontSize = 10.sp
                    )
                } else if (activeSeg != null) {
                    val (px, py, pz) = activeSeg.pointAt(currentStepT)
                    Text(
                        text = "X: %6.2f  Y: %6.2f  Z: %6.2f".format(px, py, pz),
                        color = Color(0xFFF1F5F9),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    val meshTag = if (heightMap != null) {
                        val trisK = ((heightMap.nx - 1) * (heightMap.ny - 1) * 2) / 1000
                        val eng = if (usedGpu) "GPU" else "CPU"
                        val timeTag = if (computeTimeMs > 0L) " • ${computeTimeMs}мс" else ""
                        " • $eng ${heightMap.nx}×${heightMap.ny} (${trisK}к)$timeTag"
                    } else ""
                    val fVal = activeSeg.effectiveFeedMmPerMin()
                    Text(
                        text = "Фреза: D%.1f мм • %s F%.0f%s".format(
                            activeSeg.toolD,
                            if (activeSeg.rapid) "G0" else if (activeSeg.drill) "G81" else "G1",
                            fVal,
                            if (isBuildingMesh) " • Расчёт..." else meshTag
                        ),
                        color = if (activeSeg.rapid) Color(0xFF38BDF8) else Color(0xFF4ADE80),
                        fontSize = 10.sp
                    )
                } else {
                    Text("Координаты: X: 0.00  Y: 0.00  Z: 0.00", color = Color(0xFF94A3B8), fontSize = 11.sp)
                }
            }
        }
    }

    if (showInternalGridDialog) {
        com.example.ui.dialogs.GridDialog(
            initialSizeMm = gridSizeMm,
            stockWidth = stock?.x ?: 100.0,
            stockHeight = stock?.y ?: 80.0,
            onDismiss = { showInternalGridDialog = false },
            onConfirm = {
                onChangeGridSize(it)
                showInternalGridDialog = false
            }
        )
    }
}
