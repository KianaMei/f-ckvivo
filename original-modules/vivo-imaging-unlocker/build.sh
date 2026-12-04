#!/bin/sh
# VivoImagingUnlocker (modern libxposed API 102) 构建脚本
# 复用 shared/build-lib.sh 与 shared/libs/libxposed-api-102.jar
set -eu

project_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
repo_root=$(CDPATH= cd -- "$project_dir/../.." && pwd)
. "$repo_root/shared/build-lib.sh"

init_repo_env "$repo_root"
detect_toolchain 1

build_dir="$project_dir/build"
outputs_dir=${OUTPUT_DIR:-"$project_dir/dist"}
version_code=${VERSION_CODE:-6}
version_name=${VERSION_NAME:-0.1.5}

keystore=${SIGNING_KEYSTORE:-"$SIGNING_DIR/vivoimagingunlocker.keystore"}
ks_pass=${SIGNING_STORE_PASSWORD:-vivoimagingunlocker}
key_alias=${SIGNING_KEY_ALIAS:-vivoimagingunlocker}
key_pass=${SIGNING_KEY_PASSWORD:-$ks_pass}

api_jar="$SHARED_LIBS/libxposed-api-102.jar"
[ -f "$api_jar" ] || { echo "缺少共享库: $api_jar" >&2; exit 1; }

rm -rf "$build_dir"
mkdir -p "$build_dir/stubs" "$build_dir/META-INF/xposed" "$outputs_dir"

unzip -q -o "$api_jar" -d "$build_dir/stubs"
compile_java_dir "$project_dir/src" "$android_jar_w;$(w "$build_dir/stubs")" "$build_dir/classes"
dex_classes "$build_dir/classes" "$(w "$build_dir/stubs")" "$build_dir/dex" 30

# Windows 资源管理器会在目录里落 desktop.ini，aapt2 遇到即报 invalid file path；先干净暂存到 build/ 再编译
res_stage="$build_dir/res"
mkdir -p "$res_stage"
(
  cd "$project_dir/res"
  find . -type d -exec mkdir -p "$res_stage/{}" \;
  find . -type f ! -name 'desktop.ini' -exec cp {} "$res_stage/{}" \;
)
"$build_tools/aapt2.exe" compile --dir "$(w "$res_stage")" -o "$(w "$build_dir/resources.zip")"
"$build_tools/aapt2.exe" link \
  -I "$android_jar_w" \
  --manifest "$(w "$project_dir/AndroidManifest.xml")" \
  --min-sdk-version 30 --target-sdk-version 35 \
  --version-code "$version_code" --version-name "$version_name" \
  -o "$(w "$build_dir/unsigned.apk")" "$(w "$build_dir/resources.zip")"

cp "$build_dir/dex/classes.dex" "$build_dir/classes.dex"
cp "$project_dir/module-meta/module.prop" "$build_dir/META-INF/xposed/module.prop"
cp "$project_dir/module-meta/java_init.list" "$build_dir/META-INF/xposed/java_init.list"
cp "$project_dir/module-meta/scope.list" "$build_dir/META-INF/xposed/scope.list"
(
  cd "$build_dir"
  zip_add unsigned.apk classes.dex \
    META-INF/xposed/module.prop \
    META-INF/xposed/java_init.list \
    META-INF/xposed/scope.list
)

ensure_keystore "$keystore" "$key_alias" "$ks_pass" "$key_pass" \
  "CN=VivoImagingUnlocker, OU=Local, O=Local, L=Local, ST=Local, C=CN"

signed_apk="$outputs_dir/VivoImagingUnlocker-$version_name.apk"
align_and_sign "$build_dir/unsigned.apk" "$build_dir/aligned.apk" "$signed_apk" \
  "$keystore" "$key_alias" "$ks_pass" "$key_pass" false

echo "OK -> $signed_apk"
