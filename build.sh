#!/usr/bin/env bash
# 无 Gradle 构建：javac -> d8 -> aapt2 -> 注入 META-INF/xposed -> zipalign -> apksigner
set -euo pipefail
cd "$(dirname "$0")"

SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/android-sdk}}
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) EXE=.exe; CP_SEP=';' ;;
  *) EXE=; CP_SEP=':' ;;
esac

BT=${BUILD_TOOLS_DIR:-}
if [ -z "$BT" ]; then
  for v in 35.0.0 36.0.0 37.0.0; do
    if [ -f "$SDK/build-tools/$v/aapt2$EXE" ]; then
      BT="$SDK/build-tools/$v"
      break
    fi
  done
fi
if [ -z "${BT:-}" ]; then
  echo "找不到 Android build-tools，请设置 ANDROID_HOME（或 BUILD_TOOLS_DIR）" >&2
  exit 1
fi

AJAR=""
for p in android-35 android-36 android-36.1 android-37.0 android-37; do
  if [ -f "$SDK/platforms/$p/android.jar" ]; then
    AJAR="$SDK/platforms/$p/android.jar"
    break
  fi
done
if [ -z "$AJAR" ]; then
  echo "找不到 Android platform android.jar，请安装 platforms;android-35+（或设置 ANDROID_HOME）" >&2
  exit 1
fi

API=libs/libxposed-api-102.jar
D8_JAR="$BT/lib/d8.jar"
SIGNER_JAR="$BT/lib/apksigner.jar"
OUT=build
rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex"

echo "[1/6] javac"
javac -nowarn -Xlint:-options --release 17 -encoding UTF-8 \
  -cp "$AJAR$CP_SEP$API" -d "$OUT/classes" $(find src -name '*.java')

echo "[2/6] d8"
java -cp "$D8_JAR" com.android.tools.r8.D8 --release --min-api 31 \
  --lib "$AJAR" --classpath "$API" --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class')

echo "[3/6] aapt2"
"$BT/aapt2$EXE" compile --dir res -o "$OUT/res.zip"
"$BT/aapt2$EXE" link -I "$AJAR" --manifest AndroidManifest.xml \
  -o "$OUT/base.apk" "$OUT/res.zip"

echo "[4/6] pack dex + META-INF/xposed"
python - "$OUT" <<'PY'
import shutil, sys, zipfile
out = sys.argv[1]
shutil.copyfile(f"{out}/base.apk", f"{out}/unsigned.apk")
with zipfile.ZipFile(f"{out}/unsigned.apk", "a", zipfile.ZIP_DEFLATED) as z:
    z.write(f"{out}/dex/classes.dex", "classes.dex")
    for n in ("module.prop", "java_init.list", "scope.list"):
        z.write(f"xposed/{n}", f"META-INF/xposed/{n}")
PY

echo "[5/6] zipalign"
"$BT/zipalign$EXE" -p -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

echo "[6/6] apksigner"
KS=${KEYSTORE_PATH:-keystore.jks}
KS_PASS=${KEYSTORE_PASSWORD:-android}
KEY_ALIAS=${KEY_ALIAS:-originlivefix}
KEY_PASS=${KEY_PASSWORD:-$KS_PASS}
if [ ! -f "$KS" ]; then
  KEYTOOL_BIN=${KEYTOOL:-}
  if [ -z "$KEYTOOL_BIN" ]; then
    if command -v keytool >/dev/null 2>&1; then
      KEYTOOL_BIN=keytool
    else
      JHOME=$(java -XshowSettings:properties -version 2>&1 | sed -n 's/^ *java.home = //p' | head -1)
      if command -v cygpath >/dev/null 2>&1 && [ -n "$JHOME" ]; then
        JHOME=$(cygpath -u "$JHOME")
      fi
      if [ -f "$JHOME/bin/keytool.exe" ]; then
        KEYTOOL_BIN="$JHOME/bin/keytool.exe"
      else
        KEYTOOL_BIN="$JHOME/bin/keytool"
      fi
    fi
  fi
  echo "  生成签名密钥 $KS（仅用于本地测试，请勿提交）"
  "$KEYTOOL_BIN" -genkeypair -keystore "$KS" -storepass "$KS_PASS" -keypass "$KEY_PASS" \
    -alias "$KEY_ALIAS" -keyalg RSA -keysize 2048 -validity 36500 \
    -dname 'CN=OriginLiveFix' >/dev/null 2>&1
fi
java -jar "$SIGNER_JAR" sign --ks "$KS" --ks-pass "pass:$KS_PASS" \
  --ks-key-alias "$KEY_ALIAS" --key-pass "pass:$KEY_PASS" \
  --out "$OUT/OriginLiveFix.apk" "$OUT/aligned.apk"
java -jar "$SIGNER_JAR" verify --verbose "$OUT/OriginLiveFix.apk" | head -6
echo "OK -> $(pwd)/$OUT/OriginLiveFix.apk"
