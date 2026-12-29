package com.example.ui.components.gl

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.util.Log
import android.view.TextureView

/**
 * Hardware-accelerated OpenGL ES 2.0 TextureView hosting [CncGLRenderer].
 *
 * Uses TextureView instead of SurfaceView/GLSurfaceView so continuous resizing (e.g. dragging
 * the split-pane divider in Compose) composites atomically inside HWUI without triggering
 * asynchronous BLASTBufferQueue "rejecting buffer" errors or black-border lag.
 */
class CncGLTextureView(
    context: Context,
    private val renderer: CncGLRenderer
) : TextureView(context), TextureView.SurfaceTextureListener {

    private val threadLock = Object()
    private var renderThread: GLRenderThread? = null
    private var paused = false

    init {
        isOpaque = true
        surfaceTextureListener = this
    }

    fun requestRender() {
        synchronized(threadLock) {
            renderThread?.requestRender()
        }
    }

    fun onResume() {
        synchronized(threadLock) {
            paused = false
            renderThread?.setPaused(false)
        }
    }

    fun onPause() {
        synchronized(threadLock) {
            paused = true
            renderThread?.setPaused(true)
        }
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        val safeW = width.coerceAtLeast(1)
        val safeH = height.coerceAtLeast(1)
        surface.setDefaultBufferSize(safeW, safeH)
        synchronized(threadLock) {
            stopThreadLocked()
            val thread = GLRenderThread(surface, safeW, safeH, renderer, initiallyPaused = paused)
            renderThread = thread
            thread.start()
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        val safeW = width.coerceAtLeast(1)
        val safeH = height.coerceAtLeast(1)
        surface.setDefaultBufferSize(safeW, safeH)
        synchronized(threadLock) {
            renderThread?.onResize(safeW, safeH)
        }
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        synchronized(threadLock) {
            stopThreadLocked()
        }
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    override fun onDetachedFromWindow() {
        synchronized(threadLock) {
            stopThreadLocked()
        }
        super.onDetachedFromWindow()
    }

    private fun stopThreadLocked() {
        val t = renderThread ?: return
        renderThread = null
        t.requestExitAndWait()
    }

    private class GLRenderThread(
        private val surfaceTexture: SurfaceTexture,
        initialWidth: Int,
        initialHeight: Int,
        private val renderer: CncGLRenderer,
        initiallyPaused: Boolean
    ) : Thread("CncGLTextureThread") {

        private val lock = Object()
        private var shouldExit = false
        private var exited = false
        private var paused = initiallyPaused
        private var renderRequested = true
        private var sizeChanged = true
        private var pendingWidth = initialWidth
        private var pendingHeight = initialHeight

        private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

        fun requestRender() {
            synchronized(lock) {
                renderRequested = true
                lock.notifyAll()
            }
        }

        fun onResize(width: Int, height: Int) {
            synchronized(lock) {
                pendingWidth = width.coerceAtLeast(1)
                pendingHeight = height.coerceAtLeast(1)
                sizeChanged = true
                renderRequested = true
                lock.notifyAll()
            }
        }

        fun setPaused(isPaused: Boolean) {
            synchronized(lock) {
                paused = isPaused
                if (!paused) renderRequested = true
                lock.notifyAll()
            }
        }

        fun requestExitAndWait() {
            synchronized(lock) {
                shouldExit = true
                lock.notifyAll()
                while (!exited) {
                    try {
                        lock.wait(200L)
                    } catch (_: InterruptedException) {
                        currentThread().interrupt()
                        break
                    }
                }
            }
        }

        override fun run() {
            try {
                if (!initEgl()) {
                    Log.e(TAG, "Failed to initialize EGL14 for TextureView")
                    return
                }
                renderer.onSurfaceCreated(null, null)

                var curW = 0
                var curH = 0
                while (true) {
                    val drawW: Int
                    val drawH: Int
                    val applySize: Boolean

                    synchronized(lock) {
                        while (!shouldExit && (paused || !renderRequested)) {
                            try {
                                lock.wait()
                            } catch (_: InterruptedException) {
                                currentThread().interrupt()
                                shouldExit = true
                            }
                        }
                        if (shouldExit) break
                        renderRequested = false
                        applySize = sizeChanged || pendingWidth != curW || pendingHeight != curH
                        drawW = pendingWidth
                        drawH = pendingHeight
                        sizeChanged = false
                    }

                    if (applySize) {
                        curW = drawW
                        curH = drawH
                        renderer.onSurfaceChanged(null, curW, curH)
                    }

                    renderer.onDrawFrame(null)
                    if (!EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
                        val err = EGL14.eglGetError()
                        if (err == EGL14.EGL_CONTEXT_LOST) {
                            Log.w(TAG, "EGL context lost — exiting render thread")
                            break
                        }
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Error in GLTextureThread", t)
            } finally {
                releaseEgl()
                synchronized(lock) {
                    exited = true
                    lock.notifyAll()
                }
            }
        }

        private fun initEgl(): Boolean {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) return false

            val version = IntArray(2)
            if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) return false

            val config = chooseConfig(24) ?: chooseConfig(16) ?: return false

            val ctxAttribs = intArrayOf(
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
                EGL14.EGL_NONE
            )
            eglContext = EGL14.eglCreateContext(eglDisplay, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            if (eglContext == EGL14.EGL_NO_CONTEXT) return false

            val surfAttribs = intArrayOf(EGL14.EGL_NONE)
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, config, surfaceTexture, surfAttribs, 0)
            if (eglSurface == EGL14.EGL_NO_SURFACE) return false

            return EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
        }

        private fun chooseConfig(depthBits: Int): EGLConfig? {
            val attribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, depthBits,
                EGL14.EGL_STENCIL_SIZE, 0,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            val ok = EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, numConfigs, 0)
            return if (ok && numConfigs[0] > 0) configs[0] else null
        }

        private fun releaseEgl() {
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(
                    eglDisplay,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT
                )
                if (eglSurface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(eglDisplay, eglSurface)
                    eglSurface = EGL14.EGL_NO_SURFACE
                }
                if (eglContext != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(eglDisplay, eglContext)
                    eglContext = EGL14.EGL_NO_CONTEXT
                }
                EGL14.eglTerminate(eglDisplay)
                eglDisplay = EGL14.EGL_NO_DISPLAY
            }
        }

        companion object {
            private const val TAG = "CncGLTextureView"
        }
    }
}
