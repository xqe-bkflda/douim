#!/usr/bin/env bash
# build.sh —— 抖IM 构建脚本
#
# 不用 Gradle，只用 aapt2 / javac / d8 三件套。
# 用法：改好下面的路径后 `bash build.sh`
set -euo pipefail
PROJ=$(cd "$(dirname "$0")" && pwd)
cd "$PROJ/app"

# ---------------- 改这里 ----------------
ANDROID_JAR=${ANDROID_JAR:-/path/to/android.jar}
ANDROID_D8=${ANDROID_D8:-/path/to/d8.jar}
ANDROID_AAPT2=${ANDROID_AAPT2:-aapt2}
ANDROID_ZIPALIGN=${ANDROID_ZIPALIGN:-zipalign}
ANDROID_APKSIGNER=${ANDROID_APKSIGNER:-apksigner}
ANDROID_KS=${ANDROID_KS:-$PROJ/debug.keystore}
ANDROID_MIN_SDK=${ANDROID_MIN_SDK:-21}
ANDROID_TARGET_SDK=${ANDROID_TARGET_SDK:-34}
# aapt2 link 用的资源表。留空则用 ANDROID_JAR。
# 老版本 aapt2 读不了新 jar 的资源表时，单独指向 framework-res.apk。
ANDROID_RES=${ANDROID_RES:-$ANDROID_JAR}
# ---------------------------------------

B=$PROJ/build
rm -rf "$B"; mkdir -p "$B/gen" "$B/classes" "$B/dex"

echo "[1/6] aapt2 compile"
if [ -d res ]; then
  "$ANDROID_AAPT2" compile --dir res -o "$B/res.zip"
fi

echo "[2/6] aapt2 link"
LINK=(-o "$B/base.apk" -I "$ANDROID_RES" --manifest AndroidManifest.xml
      --java "$B/gen" --auto-add-overlay
      --min-sdk-version "$ANDROID_MIN_SDK" --target-sdk-version "$ANDROID_TARGET_SDK")
[ -f "$B/res.zip" ] && LINK+=("$B/res.zip")
"$ANDROID_AAPT2" link "${LINK[@]}"

echo "[3/6] javac"
SRC=$(find src "$B/gen" -name '*.java')
javac -source 8 -target 8 -nowarn -bootclasspath "$ANDROID_JAR" -d "$B/classes" $SRC

echo "[4/6] d8"
java -cp "$ANDROID_D8" com.android.tools.r8.D8 --lib "$ANDROID_JAR" \
  --min-api "$ANDROID_MIN_SDK" --output "$B/dex" $(find "$B/classes" -name '*.class')

echo "[5/6] package + zipalign"
python3 - "$B/base.apk" "$B/dex/classes.dex" "$B/unsigned.apk" "$PROJ/app/assets" <<'PY'
import sys, zipfile, shutil, os
base, dex, out = sys.argv[1:4]
assets = sys.argv[4]
shutil.copy(base, out)
with zipfile.ZipFile(out, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex")
    if os.path.isdir(assets):
        for root, _, files in os.walk(assets):
            for f in files:
                full = os.path.join(root, f)
                rel = os.path.relpath(full, os.path.dirname(assets.rstrip("/")))
                z.write(full, rel.replace(os.sep, "/"))
PY
"$ANDROID_ZIPALIGN" -f -p 4 "$B/unsigned.apk" "$B/aligned.apk"

echo "[6/6] sign"
"$ANDROID_APKSIGNER" sign --ks "$ANDROID_KS" --ks-pass pass:android --key-pass pass:android \
  --out "$PROJ/douim.apk" "$B/aligned.apk"
"$ANDROID_APKSIGNER" verify "$PROJ/douim.apk"

echo "产物: $PROJ/douim.apk"
