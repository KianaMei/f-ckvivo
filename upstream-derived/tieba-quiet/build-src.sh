#!/bin/sh
# 从 forks/tiebaquiet 上游源码叠加 upstream-derived/tieba-quiet/ 的本地签名、自校验与帖子页去广补丁，构建贴吧静净（TiebaQuiet）
# 用法：sh upstream-derived/tieba-quiet/build-src.sh
set -eu

project_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
repo_root=$(CDPATH= cd -- "$project_dir/../.." && pwd)
. "$repo_root/shared/build-lib.sh"

init_repo_env "$repo_root"
if [ ! -d "$FORKS_DIR/tiebaquiet" ] && [ -d "$repo_root/../fuckmyphone-cache/forks/tiebaquiet" ]; then
  FORKS_DIR=$(CDPATH= cd -- "$repo_root/../fuckmyphone-cache/forks" && pwd)
fi
if [ ! -d "$LAB_CACHE/hosts" ] && [ -d "$repo_root/../fuckmyphone-cache/cache/hosts" ]; then
  LAB_CACHE=$(CDPATH= cd -- "$repo_root/../fuckmyphone-cache/cache" && pwd)
fi
detect_toolchain 0

src="$FORKS_DIR/tiebaquiet"
core="$FORKS_DIR/xposed-core-tieba"
upstream_repo="https://codefloe.com/quiet-tools/tiebaquiet.git"
core_repo="https://codefloe.com/quiet-tools/xposed-core.git"
cert_sha256="32dba87b883078ab4a7381a456ff14864daffca9956d69221a903f68299bc9eb"
keystore=${SIGNING_KEYSTORE:-"$SIGNING_DIR/tiebaquiet-port.keystore"}
[ -f "$keystore" ] || { echo "缺少签名 keystore: $keystore" >&2; exit 1; }

if [ ! -d "$src/.git" ]; then
  mkdir -p "$(dirname "$src")"
  git -c http.sslBackend=openssl clone --depth 50 "$upstream_repo" "$src"
fi
if [ ! -d "$core/.git" ]; then
  mkdir -p "$(dirname "$core")"
  git -c http.sslBackend=openssl clone --depth 50 "$core_repo" "$core"
fi

# Overlay 1: 统一使用 shared/signing/tiebaquiet-port.keystore（正斜杠绝对路径，兼容任意 FORKS_DIR）
ks_prop=$(w "$keystore" | sed 's/\\/\//g')
cat > "$src/keystore.properties" <<EOF
storeFile=$ks_prop
storePassword=tiebaquietport
keyAlias=tiebaquietport
keyPassword=tiebaquietport
EOF

# Overlay 2: 证书自校验绑定自有 cert，避免自编译包弹“非官方签名”警告
cat > "$src/release-trust.properties" <<EOF
certificateSha256=$cert_sha256
EOF

# Overlay 3: SDK 路径同步到复合构建两端
win_sdk=$(w "$android_sdk" | sed 's/\\/\\\\/g; s/:/\\:/g')
printf 'sdk.dir=%s\n' "$win_sdk" > "$src/local.properties"
cp "$src/local.properties" "$core/local.properties"

# Overlay 4: 幂等应用本地补丁（pb-ad-filter 是 local1 基线，feed patch 是 local2 增量）。
# marker 按 patch 内容的固定锚点判定，避免 CRLF / 后续叠加改动让 git apply --reverse 误判冲突。
cd "$src"
pb_applied=0
if rg -q 'f_pb_ad_filter_title' app/src/main/res/values/strings.xml     && [ -f app/src/main/java/io/github/yigenhuobah/tiebaquiet/feature/PbAdFilter.java ]; then
  pb_applied=1
fi
if [ "$pb_applied" -eq 0 ]; then
  patch_file="$project_dir/patches/pb-ad-filter.patch"
  [ -f "$patch_file" ] || { echo "FAIL: missing $patch_file" >&2; exit 1; }
  git apply --ignore-whitespace "$patch_file" || {
    echo "FAIL: local TiebaQuiet pb-ad-filter patch conflicts with the source at $src" >&2
    exit 1
  }
  echo "Applied local TiebaQuiet pb-ad-filter patch"
else
  echo "Local TiebaQuiet pb-ad-filter patch already applied"
fi

feed_applied=0
if rg -q 'f_vote_post_filter_title' app/src/main/res/values/strings.xml     && [ -f app/src/main/java/io/github/yigenhuobah/tiebaquiet/feature/FeedPostFilter.java ]; then
  feed_applied=1
fi
if [ "$feed_applied" -eq 0 ]; then
  feed_patch="$project_dir/patches/feed-vote-lottery-filter.patch"
  [ -f "$feed_patch" ] || { echo "FAIL: missing $feed_patch" >&2; exit 1; }
  git apply --ignore-whitespace "$feed_patch" || {
    echo "FAIL: local TiebaQuiet feed patch conflicts with the source at $src" >&2
    exit 1
  }
  echo "Applied local TiebaQuiet feed vote/lottery patch"
else
  echo "Local TiebaQuiet feed vote/lottery patch already applied"
fi

# 构建 Release APK（遵守 AGENTS.md §2：Windows 原生原地构建并开启 Gradle Daemon）
cd "$src"
win_core=$(w "$core" | sed 's/\\/\//g')
XPOSED_CORE_PATH="$win_core" ./gradlew :app:assembleRelease --daemon

mod_ver=$(sed -n 's/^[[:space:]]*moduleVersion[[:space:]]*=[[:space:]]*//p' gradle.properties 2>/dev/null | tr -d '\r' | head -1)
apk="$src/app/build/outputs/apk/release/tiebaquiet-${mod_ver}.apk"
[ -f "$apk" ] || { echo "release apk not found: $apk" >&2; exit 1; }

# 验收：签名指纹、4K 对齐、打包 anchors.json 与源码一致
"$build_tools/apksigner.bat" verify --print-certs "$(w "$apk")" 2>/dev/null | grep -qi "$cert_sha256" \
  || { echo "FAIL: not signed with tiebaquiet-port key" >&2; exit 1; }
"$build_tools/zipalign.exe" -c -p 4 "$(w "$apk")"
unzip -p "$apk" anchors.json > "$src/packaged-anchors.json"
cmp "$src/app/src/main/resources/anchors.json" "$src/packaged-anchors.json" \
  || { echo "FAIL: packaged anchors.json differs from source" >&2; exit 1; }
rm -f "$src/packaged-anchors.json"

outputs_dir=${OUTPUT_DIR:-"$project_dir/dist"}
mkdir -p "$outputs_dir"
out="$outputs_dir/tiebaquiet-${mod_ver}.apk"
cp "$apk" "$out"
sha256sum "$out"

printf '%s\n' "OK -> $out"
printf '%s\n' "Install (needs user consent + unlocked screen): adb install -r $out"
