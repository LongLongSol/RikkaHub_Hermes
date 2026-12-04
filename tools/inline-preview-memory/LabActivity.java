package preview.lab;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.WebChromeClient;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

public final class LabActivity extends Activity {
    private static final String TAG = "PreviewLab";
    private static final int[] MAX_HEIGHT_DP = {874, 940, 874};
    private final WebView[] views = new WebView[3];
    private final View[] hosts = new View[3];
    private ScrollView scroll;
    private LinearLayout previews;
    private boolean current;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        current = getIntent().getBooleanExtra("current", false);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xfffafafa);
        TextView header = new TextView(this);
        header.setText("Mixed inline preview");
        header.setGravity(Gravity.CENTER);
        root.addView(header, new LinearLayout.LayoutParams(-1, dp(36)));
        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        View bottom = new View(this);
        root.addView(bottom, new LinearLayout.LayoutParams(-1, dp(36)));
        previews = new LinearLayout(this);
        previews.setOrientation(LinearLayout.VERTICAL);
        previews.setGravity(Gravity.CENTER_HORIZONTAL);
        scroll.addView(previews);
        setContentView(root);
        root.post(() -> {
            if (!getIntent().getBooleanExtra("empty", false)) {
                addPreview(0, "svg.html");
                addPreview(1, "interactive.html");
                addPreview(2, "mermaid.html");
            }
            var position = new int[2];
            scroll.getLocationOnScreen(position);
            Log.i(TAG, "WINDOW width=" + root.getWidth() + " height=" + root.getHeight()
                    + " viewport=" + scroll.getHeight() + " top=" + position[1]
                    + " density=" + getResources().getDisplayMetrics().densityDpi
                    + " api=" + android.os.Build.VERSION.SDK_INT + " current=" + current
                    + " provider=" + WebView.getCurrentWebViewPackage().versionName);
        });
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private String asset(String path) {
        try (var stream = getAssets().open(path)) {
            var buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int count;
            while ((count = stream.read(chunk)) != -1) buffer.write(chunk, 0, count);
            return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException error) {
            throw new IllegalStateException(path, error);
        }
    }

    private void addPreview(int index, String asset) {
        WebView web = LabHost.create(this);
        views[index] = web;
        web.setBackgroundColor(Color.TRANSPARENT);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setUseWideViewPort(true);
        web.getSettings().setLoadWithOverviewMode(true);
        web.getSettings().setAllowFileAccess(true);
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onConsoleMessage(ConsoleMessage message) {
                if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    Log.e(TAG, "WEB_ERROR index=" + index + " " + message.message());
                }
                return false;
            }
        });
        if (index == 2) web.addJavascriptInterface(new Bridge(index), "AndroidInterface");
        else web.addJavascriptInterface(new Bridge(index), "AndroidPreviewBridge");
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) {
                if (index == 0) {
                    view.evaluateJavascript(asset("svg-12.js"), null);
                    view.postDelayed(() -> view.evaluateJavascript(asset("svg-64.js"), null), 2200);
                    view.postDelayed(() -> view.evaluateJavascript(asset("svg-200.js"), null), 4400);
                }
            }
        });
        View host = current ? LabHost.current(this, web) : baselineHost(web);
        hosts[index] = host;
        var params = new LinearLayout.LayoutParams(dp(300), dp(index == 2 ? MAX_HEIGHT_DP[index] : 120));
        params.bottomMargin = dp(8);
        previews.addView(host, params);
        web.loadUrl("file:///android_asset/" + asset);
    }

    private FrameLayout baselineHost(WebView web) {
        FrameLayout host = new FrameLayout(this);
        web.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        host.addView(web, new FrameLayout.LayoutParams(-1, -1));
        return host;
    }

    public final class Bridge {
        private final int index;

        Bridge(int index) { this.index = index; }

        @JavascriptInterface public void onContentHeight(int cssPx) {
            runOnUiThread(() -> {
                var host = hosts[index];
                if (host == null) return;
                var params = host.getLayoutParams();
                int nextHeight = dp(index == 2 ? MAX_HEIGHT_DP[index]
                        : Math.max(120, Math.min(cssPx, MAX_HEIGHT_DP[index])));
                if (params.height != nextHeight) {
                    params.height = nextHeight;
                    host.setLayoutParams(params);
                }
                Log.i(TAG, "HEIGHT index=" + index + " css=" + cssPx + " host=" + params.height);
            });
        }

        @JavascriptInterface public void setInteractiveTouch(boolean enabled) {
            runOnUiThread(() -> {
                WebView web = views[index];
                if (web != null && web.getParent() != null) {
                    web.getParent().requestDisallowInterceptTouchEvent(enabled);
                }
            });
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String stage = intent.getStringExtra("stage");
        if (stage == null) return;
        if (stage.equals("release")) {
            releasePreviews();
            return;
        }
        if (stage.equals("interaction")) {
            checkInteraction();
            return;
        }
        if (stage.equals("html-stream")) {
            checkHtmlStream();
            return;
        }
        int y;
        switch (stage) {
            case "svg-bottom": y = hosts[0].getTop() + dp(690); break;
            case "html-top": y = hosts[1].getTop() - dp(70); break;
            case "html-bottom": y = hosts[1].getTop() + dp(690); break;
            case "mermaid": y = hosts[2].getTop() + dp(130); break;
            default: y = 0;
        }
        scroll.scrollTo(0, y);
        scroll.postDelayed(() -> {
            long total = 0;
            StringBuilder sizes = new StringBuilder();
            StringBuilder heights = new StringBuilder();
            Rect visible = new Rect();
            for (int i = 0; i < views.length; i++) {
                if (current && views[i].getDrawingCache(true) != null) {
                    throw new IllegalStateException("The WebView also has its own software bitmap");
                }
                var bitmap = current ? null : views[i].getDrawingCache(true);
                // The drawing cache is disabled by default. Querying it does not build one.
                long bytes = current ? LabHost.bitmapBytes(hosts[i])
                        : bitmap == null || bitmap.isRecycled() ? 0 : bitmap.getAllocationByteCount();
                if (current) {
                    // The same WebView stays attached even when its host has scrolled out of view.
                    if (!views[i].isAttachedToWindow()) {
                        throw new IllegalStateException("Preview " + i + " detached during scroll");
                    }
                    View host = hosts[i];
                    long expected = host.getLocalVisibleRect(visible)
                            && visible.intersect(0, 0, host.getWidth(), host.getHeight())
                            ? 4L * visible.width() * visible.height() : 0;
                    if (bytes != expected) {
                        throw new IllegalStateException("Preview " + i + " at " + stage
                                + " owns " + bytes + " bitmap bytes, expected " + expected);
                    }
                }
                total += bytes;
                sizes.append(' ').append(bytes);
                heights.append(' ').append(views[i].getHeight());
            }
            Log.i(TAG, "SAMPLE " + stage + " y=" + scroll.getScrollY()
                    + " total=" + total + " layers=" + sizes + " heights=" + heights);
        }, 500);
    }

    private void checkInteraction() {
        scroll.scrollTo(0, hosts[1].getTop() - dp(70));
        scroll.postDelayed(() -> {
            var position = new int[2];
            views[1].getLocationInWindow(position);
            long now = android.os.SystemClock.uptimeMillis();
            sendTouch(now, MotionEvent.ACTION_DOWN, position[0] + dp(55), position[1] + dp(30));
            sendTouch(now, MotionEvent.ACTION_UP, position[0] + dp(55), position[1] + dp(30));
            sendTouch(now, MotionEvent.ACTION_DOWN, position[0] + dp(85), position[1] + dp(119));
            scroll.postDelayed(() -> {
                sendTouch(now, MotionEvent.ACTION_MOVE, position[0] + dp(160), position[1] + dp(123));
                sendTouch(now, MotionEvent.ACTION_UP, position[0] + dp(160), position[1] + dp(123));
                // Keep the same native child while it passes out of view and back.
                scroll.scrollTo(0, 0);
                scroll.postDelayed(() -> {
                    scroll.scrollTo(0, hosts[1].getTop() - dp(70));
                    views[1].evaluateJavascript("window.reportState()", value -> Log.i(TAG, "HTML " + value));
                }, 600);
            }, 250);
        }, 600);
    }

    private void sendTouch(long down, int action, float x, float y) {
        var properties = new MotionEvent.PointerProperties();
        properties.id = 0;
        properties.toolType = MotionEvent.TOOL_TYPE_FINGER;
        var coordinates = new MotionEvent.PointerCoords();
        coordinates.x = x;
        coordinates.y = y;
        coordinates.pressure = action == MotionEvent.ACTION_UP ? 0 : 1;
        var event = MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), action, 1,
                new MotionEvent.PointerProperties[] { properties },
                new MotionEvent.PointerCoords[] { coordinates },
                0, 0, 1, 1, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        dispatchTouchEvent(event);
        event.recycle();
    }

    private void checkHtmlStream() {
        WebView web = views[1];
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) {
                update(1, 260);
                view.postDelayed(() -> update(2, 440), 1800);
                view.postDelayed(() -> update(3, 670), 3600);
            }
        });
        web.loadUrl("file:///android_asset/html-shell.html");
    }

    private void update(int step, int height) {
        String body = "<section style='height:" + height + "px'>Step " + step + "</section>";
        views[1].evaluateJavascript("window.__updateHtml('', " + org.json.JSONObject.quote(body) + ")", result ->
                views[1].evaluateJavascript("document.body.textContent.includes('Step " + step + "')",
                        present -> Log.i(TAG, "HTML_STREAM " + step + " " + present)));
    }

    private void releasePreviews() {
        for (int i = 0; i < views.length; i++) {
            WebView web = views[i];
            if (web == null) continue;
            // Exercise both renderer release while attached and whole-item detachment.
            ViewGroup parent = (ViewGroup) web.getParent();
            boolean childFirst = i % 2 == 0;
            if (childFirst) parent.removeView(web);
            else previews.removeView(hosts[i]);
            if (current && LabHost.bitmapBytes(hosts[i]) != 0) {
                throw new IllegalStateException("Released preview still owns a viewport bitmap");
            }
            if (childFirst) previews.removeView(hosts[i]);
            else parent.removeView(web);
            web.destroy();
            views[i] = null;
            hosts[i] = null;
        }
        Log.i(TAG, "RELEASED");
    }
}
