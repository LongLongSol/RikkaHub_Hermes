#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."

revision=${1:?provide base commit or working}
out=${2:?provide absolute output directory}
: "${ANDROID_HOME:?point ANDROID_HOME to the Android SDK}"
platform=${LAB_ANDROID_JAR:-"$ANDROID_HOME/platforms/android-32/android.jar"}
build_tools=${LAB_BUILD_TOOLS:-"$ANDROID_HOME/build-tools/34.0.0"}
sources=tools/inline-preview-memory
mkdir -p "$out"/{assets,classes,dex,src}
python3 "$sources/prepare.py" "$revision" "$out/assets"

if [[ "$revision" == working ]]; then
    cp "$sources/LabHost.java" "$out/src/LabHost.java"
    cp ui/src/main/java/me/rerere/ui/webview/ViewportSoftwareLayer.java "$out/src/"
else
    cat > "$out/src/LabHost.java" <<'JAVA'
package preview.lab;

import android.content.Context;
import android.view.View;
import android.webkit.WebView;

final class LabHost {
    static WebView create(Context context) {
        return new WebView(context);
    }

    static View current(Context context, WebView child) {
        throw new UnsupportedOperationException();
    }

    static int bitmapBytes(View host) {
        throw new UnsupportedOperationException();
    }
}
JAVA
fi

javac --release 11 -cp "$platform" -d "$out/classes" "$sources/LabActivity.java" "$out"/src/*.java
jar cf "$out/classes.jar" -C "$out/classes" .
"$build_tools/d8" --min-api 31 --lib "$platform" --output "$out/dex" "$out/classes.jar"
"$build_tools/aapt2" link -I "$platform" --manifest "$sources/AndroidManifest.xml" \
    -A "$out/assets" -o "$out/unsigned.apk"
jar uf "$out/unsigned.apk" -C "$out/dex" classes.dex
if [[ ! -f "$out/../lab.p12" ]]; then
    keytool -genkeypair -keystore "$out/../lab.p12" -storepass previewlab -dname "CN=Inline Preview Lab" \
        -alias lab -keyalg RSA -validity 3650
fi
"$build_tools/apksigner" sign --ks "$out/../lab.p12" --ks-pass pass:previewlab \
    --out "$out/preview-lab.apk" "$out/unsigned.apk"
