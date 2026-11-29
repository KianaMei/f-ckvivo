#!/bin/sh
# 编译 LiquidGlassCore.java 为轻量 DEX 并嵌入 original-modules/tg-clients/liquid_glass_global.py
set -eu

script_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
tg_dir=$(CDPATH= cd -- "$script_dir/.." && pwd)
repo_root=$(CDPATH= cd -- "$tg_dir/../.." && pwd)

. "$repo_root/shared/build-lib.sh"
init_repo_env "$repo_root"
detect_toolchain 1

work="$LAB_CACHE/tg-clients/liquid_glass_build"
stub_src="$work/stubs"
stub_cls="$work/stub_classes"
core_cls="$work/core_classes"
dex_out="$work/dex"

rm -rf "$work"
mkdir -p "$stub_src/de/robv/android/xposed" "$stub_cls" "$core_cls" "$dex_out"

# 编译期 AliuHook XposedBridge 最小桩（不打包进 DEX）
cat > "$stub_src/de/robv/android/xposed/XC_MethodHook.java" <<'EOF'
package de.robv.android.xposed;

import java.lang.reflect.Member;

public abstract class XC_MethodHook {
    public void beforeHookedMethod(MethodHookParam param) {}
    public void afterHookedMethod(MethodHookParam param) {}

    public static final class MethodHookParam {
        public Member method;
        public Object thisObject;
        public Object[] args;
        public Object getResult() { return null; }
        public void setResult(Object result) {}
        public Throwable getThrowable() { return null; }
        public boolean hasThrowable() { return false; }
    }

    public class Unhook {
        public void unhook() {}
    }
}
EOF

cat > "$stub_src/de/robv/android/xposed/XposedBridge.java" <<'EOF'
package de.robv.android.xposed;

import java.lang.reflect.Member;

public class XposedBridge {
    public static XC_MethodHook.Unhook hookMethod(Member member, XC_MethodHook callback) {
        return null;
    }
}
EOF

echo "[1/3] 编译 Xposed 桩与 LiquidGlassCore.java ..."
"$javac_bin" --release 8 -encoding UTF-8 -d "$(w "$stub_cls")" \
  "$(w "$stub_src/de/robv/android/xposed/XC_MethodHook.java")" \
  "$(w "$stub_src/de/robv/android/xposed/XposedBridge.java")"

"$javac_bin" --release 8 -encoding UTF-8 \
  -cp "$(w "$android_jar");$(w "$stub_cls")" \
  -d "$(w "$core_cls")" \
  "$(w "$script_dir/LiquidGlassCore.java")"

echo "[2/3] 生成 classes.dex (min-api 26) ..."
if [ -f "$build_tools/d8.bat" ]; then
  d8_cmd="$build_tools/d8.bat"
else
  d8_cmd="$build_tools/d8"
fi

class_files=$(find "$core_cls" -name '*.class' | sort)
# shellcheck disable=SC2046
"$d8_cmd" --min-api 26 --release --lib "$(w "$android_jar")" --classpath "$(w "$stub_cls")" --output "$(w "$dex_out")" $(for f in $class_files; do w "$f"; done)

dex_file="$dex_out/classes.dex"
[ -f "$dex_file" ] || { echo "d8 未产出 classes.dex" >&2; exit 1; }
echo "      classes.dex 大小: $(wc -c < "$dex_file") 字节"

echo "[3/3] 压缩并更新 liquid_glass_global.py 内的 DEX 载荷块 ..."
python - "$(w "$dex_file")" "$(w "$tg_dir/liquid_glass_global.py")" <<'PY'
import base64, hashlib, re, sys, zlib

dex_path, py_path = sys.argv[1], sys.argv[2]
raw = open(dex_path, "rb").read()
comp = zlib.compress(raw, 9)
b64 = base64.b64encode(comp).decode("ascii")
lines = [b64[i:i+76] for i in range(0, len(b64), 76)]
block = '# <LIQUID_GLASS_DEX_START>\n_DEX_BASE64 = """\n' + "\n".join(lines) + '\n"""\n# <LIQUID_GLASS_DEX_END>'

src = open(py_path, "r", encoding="utf-8").read()
pat = re.compile(r"# <LIQUID_GLASS_DEX_START>.*?# <LIQUID_GLASS_DEX_END>", re.S)
if not pat.search(src):
    raise SystemExit("ERROR: liquid_glass_global.py 中未找到 DEX 占位块")
new_src = pat.sub(block, src, count=1)
with open(py_path, "w", encoding="utf-8", newline="\n") as f:
    f.write(new_src)

print(f"      DEX raw={len(raw)}B, zlib={len(comp)}B, b64={len(b64)}B, sha256={hashlib.sha256(raw).hexdigest()[:16]}")
PY
echo "完成！"
