#!/bin/bash
# 在 arm64 的 Arch 容器里编译 Croli 网关 APK。
#
# 难点：Google 只发布 x86-64 的 aapt2，arm64 上跑不了。
# 解法：用 qemu-x86_64 加一套 x86-64 的 glibc 根文件系统包一层。
#
# 用法：
#   ./build.sh                # release
#   ./build.sh debug          # debug
#   ./build.sh --with-creds   # 从 ~/.config/croli-gateway/accounts/ 注入凭据
set -euo pipefail
cd "$(dirname "$0")"

export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$HOME/.gradle}"

AAPT2_WRAP="$ANDROID_HOME/bin/aapt2"
X86_ROOT="$HOME/AI agent/Codex/3D-Gameplay-demo-work/.cache/android-toolchain/linux-x64"

die() { echo "错误: $*" >&2; exit 1; }

# ---------- 检查 ----------
[ -x "$ANDROID_HOME/build-tools/35.0.0/aapt2" ] || die "缺 aapt2：$ANDROID_HOME/build-tools/35.0.0/aapt2"
[ -d "$X86_ROOT" ] || die "缺 x86-64 根文件系统：$X86_ROOT
（aapt2 是 x86-64 的，需要它 + qemu 才能跑）"

# ---------- aapt2 wrapper ----------
mkdir -p "$ANDROID_HOME/bin"
cat > "$AAPT2_WRAP" <<EOF
#!/bin/bash
exec qemu-x86_64 -L "$X86_ROOT" "$ANDROID_HOME/build-tools/35.0.0/aapt2" "\$@"
EOF
chmod +x "$AAPT2_WRAP"

# ---------- local.properties ----------
echo "sdk.dir=$ANDROID_HOME" > local.properties

# ---------- 参数 ----------
TASK=assembleRelease
WITH_CREDS=0
for a in "$@"; do
  case "$a" in
    debug) TASK=assembleDebug ;;
    release) TASK=assembleRelease ;;
    --with-creds) WITH_CREDS=1 ;;
  esac
done

if [ "$WITH_CREDS" = "1" ]; then
  ACCDIR="${CROLI_ACC_DIR:-$HOME/.config/croli-gateway/accounts}"
  ACC=$(ls "$ACCDIR"/*.json 2>/dev/null | head -1)
  [ -n "$ACC" ] || die "在 $ACCDIR 里没找到账号文件"
  echo "注入凭据: $ACC"
  python3 - "$ACC" "app/src/main/java/com/croli/gateway/Bundled.java" <<'PY'
import base64, hashlib, json, subprocess, sys, tempfile, os, shutil
acc, out = sys.argv[1], sys.argv[2]
d = json.load(open(acc))
tmp = tempfile.mkdtemp()
try:
    f = os.path.join(tmp, "k.der")
    open(f, "wb").write(base64.b64decode(d["devkey"]))
    spki = subprocess.run(
        ["openssl", "pkey", "-inform", "DER", "-in", f, "-pubout", "-outform", "DER"],
        capture_output=True, check=True).stdout
    dev = hashlib.sha256(spki[-65:]).hexdigest()
finally:
    shutil.rmtree(tmp)
src = '''package com.croli.gateway;

/** 构建期注入的凭据（由 build.sh --with-creds 生成，勿提交）。 */
public final class Bundled {
    public static final String CSK = "%s";
    public static final String DEVKEY = "%s";
    public static final String DEVICE_ID = "%s";
    public static final String LABEL = "%s";
}
''' % (d["csk"], d["devkey"], dev, d.get("label") or d.get("id") or "account")
open(out, "w").write(src)
print("   deviceId:", dev)
PY
else
  cat > app/src/main/java/com/croli/gateway/Bundled.java <<'EOF'
package com.croli.gateway;

/** 构建期注入的凭据。默认全空 —— 用户装好后自己登录。 */
public final class Bundled {
    public static final String CSK = "";
    public static final String DEVKEY = "";
    public static final String DEVICE_ID = "";
    public static final String LABEL = "";
}
EOF
  echo "空凭据（分发版）"
fi

# ---------- 构建 ----------
echo "==> gradle $TASK"
gradle ":app:$TASK" --no-daemon \
  -Pandroid.aapt2FromMavenOverride="$AAPT2_WRAP"

APK="app/build/outputs/apk/release/app-release.apk"
[ "$TASK" = "assembleDebug" ] && APK="app/build/outputs/apk/debug/app-debug.apk"
echo
echo "✅ $(ls -la "$APK" | awk '{printf "%.2f MB", $5/1048576}')  $APK"
