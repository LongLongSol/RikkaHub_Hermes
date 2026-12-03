package me.rerere.ui.webview

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Rect
import android.util.Log
import android.view.View
import android.widget.FrameLayout

/**
 * Draws a full-size WebView through a bitmap that only covers the on-screen part of the preview.
 *
 * Android 12 cannot composite a WebView draw functor inside the chat's scrolling layers, so inline
 * previews are forced into software rendering (see `configureInlinePreviewRendering`). A software
 * layer is sized to the whole view, which for a tall preview means a multi-megabyte ARGB bitmap
 * per preview — and once the view is taller than the platform's drawing-cache limit (about 10 MB)
 * the bitmap cannot be allocated at all and Android skips the view, leaving the preview blank.
 *
 * This container keeps the child at its full measured size (so layout, scrolling and touch keep
 * working) but renders it into a cache that is exactly the visible rectangle. Off-screen previews
 * hold no bitmap at all, and on-screen ones cost the visible strip instead of the whole document.
 */
internal class ViewportSoftwareLayer(context: Context) : FrameLayout(context) {
    private companion object {
        const val TAG = "PreviewLayer"
    }

    private val visible = Rect()
    private var cache: Bitmap? = null
    private var cacheCanvas: Canvas? = null
    private var cacheDirty = true

    init {
        setWillNotDraw(false)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        // The child keeps its full size at the origin: clipping happens in the cache, not in layout,
        // so WebView scrolling and touch coordinates are unaffected.
        val child = getChildAt(0)
        if (child != null) {
            child.layout(0, 0, child.measuredWidth, child.measuredHeight)
        }
        updateVisibleRect()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateVisibleRect()
    }

    override fun onDetachedFromWindow() {
        releaseCache()
        super.onDetachedFromWindow()
    }

    private fun updateVisibleRect() {
        val previous = Rect(visible)
        if (!getLocalVisibleRect(visible)) {
            visible.setEmpty()
        }
        if (visible != previous) {
            cacheDirty = true
            invalidate()
        }
        if (visible.isEmpty) {
            releaseCache()
        }
    }

    private fun releaseCache() {
        if (cache != null && Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, "release layer")
        }
        cache?.recycle()
        cache = null
        cacheCanvas = null
    }

    private fun ensureCache(width: Int, height: Int): Bitmap? {
        val current = cache
        if (current != null && !current.isRecycled && current.width == width && current.height == height) {
            return current
        }
        releaseCache()
        return try {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                cache = it
                cacheCanvas = Canvas(it)
                cacheDirty = true
                if (Log.isLoggable(TAG, Log.DEBUG)) {
                    Log.d(TAG, "layer ${it.byteCount / 1024}KiB ${it.width}x${it.height}")
                }
            }
        } catch (error: OutOfMemoryError) {
            null
        }
    }

    override fun onDraw(canvas: Canvas) {
        val child = getChildAt(0) ?: return
        if (visible.isEmpty || visible.width() <= 0 || visible.height() <= 0) return
        val bitmap = ensureCache(visible.width(), visible.height()) ?: return
        if (cacheDirty) {
            val target = cacheCanvas ?: return
            target.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            target.save()
            target.translate(-visible.left.toFloat(), -visible.top.toFloat())
            child.draw(target)
            target.restore()
            cacheDirty = false
        }
        canvas.drawBitmap(bitmap, visible.left.toFloat(), visible.top.toFloat(), null)
    }

    /** The child is only ever painted into [cache]; letting the default path draw it would use the
     *  hardware draw functor that Android 12 cannot composite here. */
    override fun dispatchDraw(canvas: Canvas) = Unit

    override fun onDescendantInvalidated(child: View, target: View) {
        cacheDirty = true
        if (!visible.isEmpty) {
            invalidate(visible.left, visible.top, visible.right, visible.bottom)
        }
    }
}
