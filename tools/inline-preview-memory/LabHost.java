package preview.lab;

import android.content.Context;
import android.view.View;
import android.webkit.WebView;
import me.rerere.ui.webview.ViewportSoftwareLayer;

final class LabHost {
    static WebView create(Context context) {
        return new ViewportSoftwareLayer.ContentView(context);
    }

    static View current(Context context, WebView child) {
        return new ViewportSoftwareLayer(context, (ViewportSoftwareLayer.ContentView) child);
    }

    static View layer(View host) {
        return ((ViewportSoftwareLayer) host).getChildAt(0);
    }
}
