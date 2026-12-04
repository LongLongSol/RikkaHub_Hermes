package me.rerere.ui.webview;

import android.annotation.TargetApi;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.RenderNode;
import android.util.Log;
import android.view.View;
import android.view.ViewTreeObserver;
import android.webkit.WebView;
import android.widget.FrameLayout;
import java.util.function.Consumer;

/** Keeps a full-size WebView in software mode with a bitmap for its visible pixels. */
@TargetApi(29)
public final class ViewportSoftwareLayer extends FrameLayout {
    private static final String TAG = "ViewportSoftwareLayer";
    private final Rect viewport = new Rect();
    private final Rect visibleBounds = new Rect();
    private final Canvas softwareCanvas = new Canvas();
    private final RenderNode renderedViewport = new RenderNode(TAG);
    private final Consumer<Rect> clipToContent;
    private Bitmap bitmap;
    private ViewTreeObserver observer;
    private final ViewTreeObserver.OnPreDrawListener preDrawListener = () -> {
        updateViewport();
        return true;
    };

    public ViewportSoftwareLayer(Context context, ContentView webView) {
        this(context, webView, null);
    }

    @SuppressWarnings("deprecation")
    ViewportSoftwareLayer(Context context, ContentView webView, Consumer<Rect> clipToContent) {
        super(context);
        this.clipToContent = clipToContent;
        // Keep Chromium's software-mode preferences. Android will draw this child directly
        // into the parent's software canvas when the child has no drawing cache.
        webView.setLayerType(LAYER_TYPE_SOFTWARE, null);
        webView.destroyDrawingCache();
        webView.useParentDrawingCache = true;
        addView(webView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    public static class ContentView extends WebView {
        private boolean useParentDrawingCache;

        public ContentView(Context context) {
            super(context);
        }

        @Override
        @SuppressWarnings("deprecation")
        public void buildDrawingCache(boolean autoScale) {
            if (!useParentDrawingCache) {
                super.buildDrawingCache(autoScale);
            }
        }
    }

    View getWebView() {
        return getChildAt(0);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        observer = getViewTreeObserver();
        observer.addOnPreDrawListener(preDrawListener);
    }

    @Override
    protected void onDetachedFromWindow() {
        if (observer != null) {
            // A floating observer can be merged into the window observer during attach.
            ViewTreeObserver registered = observer.isAlive() ? observer : getViewTreeObserver();
            if (registered.isAlive()) registered.removeOnPreDrawListener(preDrawListener);
            observer = null;
        }
        clearViewport();
        super.onDetachedFromWindow();
    }

    @Override
    public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        if (!isVisible) clearViewport();
    }

    @Override
    public void onViewRemoved(View child) {
        super.onViewRemoved(child);
        if (child instanceof ContentView) {
            ((ContentView) child).useParentDrawingCache = false;
        }
        clearViewport();
    }

    @Override
    public void onDescendantInvalidated(View child, View target) {
        super.onDescendantInvalidated(child, target);
        // The child's pixels are recorded in our display list.
        invalidate();
    }

    private void updateViewport() {
        View child = getWebView();
        if (child == null || child.getVisibility() != VISIBLE || !isAttachedToWindow() || !isShown()
                || getWindowVisibility() != VISIBLE || !isHardwareAccelerated()
                || !getLocalVisibleRect(visibleBounds)
                || !visibleBounds.intersect(0, 0, getWidth(), getHeight())) {
            clearViewport();
            return;
        }
        // AndroidView's native ancestors cannot see clipping or placement in the Compose tree.
        if (clipToContent != null) clipToContent.accept(visibleBounds);
        if (visibleBounds.isEmpty()) {
            clearViewport();
        } else if (!viewport.equals(visibleBounds)) {
            if (viewport.width() != visibleBounds.width() || viewport.height() != visibleBounds.height()) {
                discardBitmap();
            }
            viewport.set(visibleBounds);
            invalidate();
        }
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        if (!canvas.isHardwareAccelerated()) {
            super.dispatchDraw(canvas);
            return;
        }
        // Compose can finish placement while drawing, after the window's pre-draw callback.
        updateViewport();
        if (viewport.isEmpty()) return;
        int left = viewport.left;
        int top = viewport.top;
        int width = viewport.width();
        int height = viewport.height();
        if (bitmap == null) {
            try {
                bitmap = Bitmap.createBitmap(getResources().getDisplayMetrics(), width, height,
                        Bitmap.Config.ARGB_8888);
            } catch (OutOfMemoryError error) {
                // Leave this draw empty, as Android does for an unavailable software layer.
                Log.w(TAG, "Could not allocate preview viewport " + width + "x" + height);
                return;
            }
        }
        Bitmap frame = bitmap;
        boolean submitted = false;
        try {
            frame.eraseColor(0);
            softwareCanvas.setBitmap(frame);
            try {
                int saveCount = softwareCanvas.save();
                try {
                    softwareCanvas.translate(-left, -top);
                    super.dispatchDraw(softwareCanvas);
                } finally {
                    softwareCanvas.restoreToCount(saveCount);
                }
            } finally {
                softwareCanvas.setBitmap(null);
            }
            // A WebView callback can release the preview during dispatchDraw.
            if (bitmap != frame || viewport.left != left || viewport.top != top) return;

            renderedViewport.setPosition(left, top, left + width, top + height);
            Canvas recording = renderedViewport.beginRecording(width, height);
            try {
                recording.drawBitmap(frame, 0f, 0f, null);
            } finally {
                renderedViewport.endRecording();
            }
            canvas.drawRenderNode(renderedViewport);
            submitted = true;
        } finally {
            if (!submitted && bitmap == frame) discardBitmap();
        }
    }

    void clearViewport() {
        if (viewport.isEmpty()) return;
        viewport.setEmpty();
        discardBitmap();
        invalidate();
    }

    private void discardBitmap() {
        renderedViewport.discardDisplayList();
        // RenderThread can still hold a reference to a submitted frame.
        bitmap = null;
    }

    /** Allocation size of the current backing bitmap, without allocating a snapshot. */
    public int getViewportBitmapBytes() {
        return bitmap == null ? 0 : bitmap.getAllocationByteCount();
    }
}
