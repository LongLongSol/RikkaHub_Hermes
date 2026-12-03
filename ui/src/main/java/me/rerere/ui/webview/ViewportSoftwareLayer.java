package me.rerere.ui.webview;

import android.content.Context;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewTreeObserver;
import android.webkit.WebView;
import android.widget.FrameLayout;

/**
 * Draws the visible part of a full-size WebView on a software layer. The child
 * keeps its original viewport, window position and native event dispatch.
 */
public final class ViewportSoftwareLayer extends FrameLayout {
    private final Rect visibleBounds = new Rect();
    private final ClipLayer layer;
    private final ViewTreeObserver.OnPreDrawListener preDrawListener = () -> {
        updateViewport();
        return true;
    };

    public ViewportSoftwareLayer(Context context, ContentView webView) {
        super(context);
        // WebView uses its layer type to configure Chromium as well as drawing.
        // Keep those software-mode preferences and put the bitmap on the parent.
        webView.useParentDrawingCache = true;
        webView.setLayerType(LAYER_TYPE_SOFTWARE, null);
        layer = new ClipLayer(context);
        layer.setLayerType(LAYER_TYPE_SOFTWARE, null);
        layer.addView(webView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        addView(layer, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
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
            // A software parent draws this child directly when there's no child bitmap.
        }
    }

    View getWebView() {
        return layer.getChildAt(0);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().addOnPreDrawListener(preDrawListener);
    }

    @Override
    protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnPreDrawListener(preDrawListener);
        layer.releaseCache();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        updateViewport();
    }

    private void updateViewport() {
        // The host is measured at the original preview size. Only this inner layout
        // gets smaller. Its child is offset by the inverse of the clipping origin.
        if (getWebView() == null || !getLocalVisibleRect(visibleBounds)) {
            visibleBounds.setEmpty();
        }
        boolean originChanged = layer.getLeft() != visibleBounds.left || layer.getTop() != visibleBounds.top;
        layer.layout(visibleBounds.left, visibleBounds.top, visibleBounds.right, visibleBounds.bottom);
        if (visibleBounds.isEmpty()) {
            layer.releaseCache();
        } else if (originChanged) {
            layer.invalidate();
        }
    }

    private static final class ClipLayer extends FrameLayout {
        ClipLayer(Context context) {
            super(context);
        }

        @Override
        protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            View child = getChildAt(0);
            if (child != null) {
                child.layout(
                        -left, -top,
                        child.getMeasuredWidth() - left,
                        child.getMeasuredHeight() - top);
            }
        }

        @Override
        public void onViewRemoved(View child) {
            super.onViewRemoved(child);
            releaseCache();
        }

        @SuppressWarnings("deprecation")
        void releaseCache() {
            destroyDrawingCache();
        }
    }
}
