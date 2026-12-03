# 贴吧静净（TiebaQuiet）本地补丁线

> 仓库规则与设备红线见 [AGENTS.md](../../AGENTS.md)。

## 1. 上游基线与本地定位

| 项目 | 值 |
|---|---|
| 模块包名 | `io.github.yigenhuobah.tiebaquiet`（libxposed API 102，纯 Java） |
| 上游仓库 | <https://codefloe.com/quiet-tools/tiebaquiet.git>（MIT） |
| 复合构建底座 | <https://codefloe.com/quiet-tools/xposed-core.git> `v0.8.1` (`59ef186`，克隆到 `forks/xposed-core-tieba/` 以与 `xhs-quietbox` 的 `0.2.0` 隔离) |
| 上游基线版本 | `v0.3.12`（`versionCode=18`，`main@71f30d3a32`） |
| 本地补丁版本 | **`0.3.12-local2`**（`versionCode=20`） |
| 适配宿主 | `com.baidu.tieba` **`22.14.1.0` (`370016512`)**（本机实测全量 DEX 核对）与 **`22.15.1.1` (`370082053`)**（通过稳定未混淆锚点 + 结构扫描双版本继承） |
| 本地签名 | [`shared/signing/tiebaquiet-port.keystore`](../../shared/signing/README.md)（alias/pass `tiebaquietport`，SHA-256 `32dba87b883078ab4a7381a456ff14864daffca9956d69221a903f68299bc9eb`，同步写入 `release-trust.properties` 避免非官方签名弹窗） |
| 竞品参考 | `zhujiu1207/TiebaTS`（`v5.3.4`）：README 明确注明 Android 16+ 存在宿主闪退问题（含 native 反检测），因此不直装，仅参考其帖子页去广思路并独立以纯 Java 补齐新版 `PageBrowser` / `PbList` / `AdBid` / `insertPostPbData` 通道 |

> **竞品跟进（2026-12-03 融合）**：`TiebaTS v5.3.4` 新增首页「投票帖 / 抽奖帖」两条过滤，与本地 `AD-11` 帖子页五层链路无重叠。已按保守口径移植为 `AD-12 vote_post_filter` / `AD-13 lottery_post_filter`：投票只认 `card_vote` / `card_multi_vote` 模板键及嵌套载荷；抽奖只认头部数据的「抽奖」前缀标签并有界递归，普通正文不误伤。两开关默认开启（遵守仓库 AD 分组既有门禁）；上游 `0.3.12` 基线未变。
>
> **local2 验证（2026-12-03）**：`:app:testDebugUnitTest` **462/462 通过**（3 skipped，含 `FeedPostFilterTest` 4 例与全部静态门禁）；构建验签 `dist/tiebaquiet-0.3.12-local2.apk`，SHA-256 `7339622a58033c9b9c26ba564f75a67338eae6c80bca7a3cccf502891b0e7136`，`tiebaquiet-port` 证书、zipalign、包内 `anchors.json` 全部通过。补丁 `patches/feed-vote-lottery-filter.patch` 以 local1 为基底，`build-src.sh` 顺序幂等应用两张补丁。

> **装机（2026-12-03）**：用户在场、亮屏解锁，`adb install -r` 返回 `Success`（按红线点过 vivo 拦截弹窗的「继续安装」）。设备侧 `versionCode=20 versionName=0.3.12-local2`，`base.apk` SHA-256 与本地一致（`7339622a…f502891b0e7136`），`system_server` / `lspd` / `zygote64` PID 前后均未变（`11380` / `11250` / `11235`）。新增 AD-12/AD-13 为默认开启，可在模块设置中单独关闭。

## 2. 为什么原版 `0.3.12` 会漏出「帖子主贴下方广告」

对本机贴吧 `22.14.1.0`（`370016512`）DEX 反编译实证发现，贴吧帖子详情页存在旧版 `PbPage` 与新版 `PageBrowser / PbList` 双架构，且原版 `TiebaQuiet 0.3.12` 仅覆盖了信息流 `TemplateAdapter.setList`（并在 `FeedCardSweeper` 中显式排除了 `CommentTemplateAdapter`）与 `PbAdFloat` 悬浮球，以下 5 条帖子详情页广告通路全部未拦：

1. **请求层**：`PbPageRequestMessage.encode(boolean)` 仍携带 `adExternalBannerStr` / `adExternalCommentStr` / `adxBearBannerStr` / `adxBearCommentStr` 与 `isReqAd`（装箱 `Integer`）；新版 `PageBrowserRequestMessage.addAdRequestMessage` 仍附带 `PB_BANNER` / `PB_COMMENT` 子请求。
2. **Protobuf 响应体与异步竞价层**：`PbPage.DataRes`、`PbList.DataRes` 及新版并行竞价 **`tbclient.AdBid.DataRes`** 都会下发或合并回写 `BannerList`（内含 `pb_banner_ad` 主贴下方横幅与 `app`/`comment_game_ad` 评论穿插广告），以及 `post_banner` / `business_promot_info` / `promotion` / `recom_ala_info` / `bjh_recommend` / `bottom_game_bar` / `pb_game_pop` / `floating_icon` 和带 `advertisement` / `is_ad_thread_post` 的广告楼层。
3. **主贴渲染前卡片插入层（`LegacyHeaderBusinessKt`）**：除首楼推荐判定（`w`）、`funad` 插入（`i`/`k`/`l`/`p`）与 `banner` 插入（`m`）外，还存在 `insertPostPbData`（22.14 混淆为 `A(ArrayList, int, ILegacyBusiness, PbData)bg`），会在首楼下方直接构造 `r8f`（`PbPostAppData`，`card_type="ad"/"adEmpty"`）塞入 `i+1`。
4. **主贴/旧版帖子列表灌入层**：主贴区 `BdTypeRecyclerView` 走 `RecyclerViewTypeAdapter.setData(List)`（旧列表走 `TypeAdapter.g(List)`），不经 `TemplateAdapter.setList`。
5. **新版评论区列表灌入层**：评论区走 `CommentTemplateAdapter.submitList(List, Runnable)` 与 `appendItems(List)`（22.14 混淆为 `O(List)`），未经过 `AD-03` 过滤。

## 3. 本地补丁内容（`patches/pb-ad-filter.patch`）

新增独立默认开启功能 **`AD-11`（`pb_ad_filter`「帖子页广告净化」）**，全量锚点收编至 `anchors.json`（22.14 基线 73 anchors + 20 classes = 93 mounts，22.15 继承展开 100 mounts），实现 5 层纵深防护：

| 层级 | 拦截点（全部未混淆类名或唯一结构定位） | 动作 |
|---|---|---|
| 1. 请求层 | `PbPageRequestMessage.encode(Z)` + `setIsReqAd(I)`；`PageBrowserRequestMessage.addAdRequestMessage(...)` | 清空 4 个广告位字符串字段并置 `isReqAd=0`；直接 `skip` 拦截 `addAdRequestMessage` |
| 2. Protobuf 层 | `tbclient.{PbPage.DataRes,PbList.DataRes,AdBid.DataRes,BannerList,Post}$Builder.build(Z)` | 构建前清空 `banner_list`、`pb_banner_ad`、`post_banner`、`bjh_recommend`、`business_promot_info`、`promotion`、`recom_ala_info`、`ad_info`、`bottom_game_bar`、`pb_game_pop`、`floating_icon`、`ad_filter`、`advertisement`、`novel_recom_card`，置 `show_adsense=0`；过滤 `post_list` 广告楼层（强制保留 `floor == 1` 主贴本体绝不误删；`List` 统一置 `Collections.emptyList()` 避免 Wire `z=false` 空指针） |
| 3. 渲染前插入层 | `LegacyHeaderBusinessKt` 结构扫描 + `PbFallingView` | 唯一结构定位首楼推荐返回 `false`；提取 `PbData` / `ILegacyBusiness` 后拦截全部 `funad` / `banner` / `insertPostPbData` 静态插入方法返回 `null`；拦截 `PbFallingView` 4 参掉落动画展示方法 |
| 4. 主贴列表兜底 | `RecyclerViewTypeAdapter.setData(List)` + `TypeAdapter` 唯一 `void(List)` | 复制式移除 `PbFirstFloorRecommendData`、`AdvertAppInfo` 及 `getType()` 命中 `AdvertAppInfo` 静态 `BdUniqueId` 常量的条目（反射缓存，不可变入参安全） |
| 5. 新版评论区兜底 | `CommentTemplateAdapter.submitList(List, Runnable)` + 唯一 `void(List)` (`appendItems`) | 复用 `CardFilter.filter` 过滤夹带进评论区的 `AdvertAppInfo` / `LegoAdCard` / 广告 `ThreadData` 卡片 |

## 4. 构建与验证

```sh
# 原地运行全部单元测试与静态门禁（含 PbAdFilterTest / AnchorContractTest / EmptyCatchGateTest / FailOpenScanTest / HostClassLiteralScanTest）
XPOSED_CORE_PATH=../fuckmyphone-cache/forks/xposed-core-tieba \
  ./gradlew :app:testDebugUnitTest --daemon

# 一键应用补丁、构建并验收签名 Release APK（输出至 upstream-derived/tieba-quiet/dist/，不入库）
sh upstream-derived/tieba-quiet/build-src.sh
```

验收清单：
- 单元测试：**458/458 通过**（0 failed，含新增 `PbAdFilterTest` 全部 6 组用例与上游全套静态门禁）；
- Release APK：`upstream-derived/tieba-quiet/dist/tiebaquiet-0.3.12-local1.apk`（SHA-256 `7d53d85d71a8bb3255e8c5d0779e7ff7436aaf225fb56fb1b375b582cbc9312c`，`apksigner verify` 命中 `tiebaquiet-port` 证书 SHA-256、`zipalign -c -p 4` 通过、包内 `anchors.json` 与源码逐字节一致）；
- 首次从官方版 `0.3.12 (18)` 切换至本自签版需**先卸载官方版再 `adb install`**（仅此一次，后续迭代同签名直接 `adb install -r` 覆盖），并在 LSPosed 中重新勾选 `com.baidu.tieba` 作用域；卸载/安装须严格遵守 [AGENTS.md §1 设备红线](../../AGENTS.md)。
