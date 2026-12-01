# zhihu-zhiliao — 知了（Zhiliao）× 知乎 11.14.0 源码适配补丁

> 仓库规则与设备红线见 [AGENTS.md](../../AGENTS.md)。

> 本目录是知了 Xposed 模块（`com.shatyuka.zhiliao`）针对知乎 `11.14.0`（`versionCode=41410`）的全量源码补丁线，全部修改保持向后兼容旧版知乎。

## 1. 上游基线与目录约定

- **上游仓库**：<https://github.com/shatyuka/Zhiliao>（GPL-3.0）
- **上游基线**：`26.02.03`（`versionCode=202602030`，commit `988eac3efb5d23f9a861c44739bfb9d1b9d030cc`，原上游自 2026-02-03 起长期未更新）
- **本地版本**：`26.02.03-adapt3`（`versionCode=202602033`）
- **源码工作副本**：`forks/zhiliao/`（被主仓 `.gitignore` 屏蔽，各自独立 `.git`）
- **补丁文件**：[`patches/adapt-zhihu-11.14.0.patch`](patches/adapt-zhihu-11.14.0.patch)
- **目标宿主**：`com.zhihu.android` `11.14.0`（`41410`），官方签名 SHA-1 `b6f997e3827be11af2fa4a153fea3fe627686602`
- **构建产物**：`dist/Zhiliao_26.02.03-adapt3.apk`（不入库）
- **协同模块说明**：`upstream-derived/liquidtab-mine` 已在 `289 / 2.1.2-mine9` 移除重叠的 `ZhihuSplashAds`，开屏广告统一交由知了 `LaunchAd` 处理。

### 社区活跃 Fork 雷达（2026-12-01 巡检）

原上游 `shatyuka/Zhiliao` 已停更近 10 个月（Open Issue `#128` 即反馈全文视图禁止全屏失效），当前社区有 4 条活跃维护分支可供参考借鉴：

| 分支 | 最新动态 | 亮点与不足 |
|---|---|---|
| `daxiaamu/Zhiliao` | `v26.11.16-beta.8`（2026-11-15） | 适配知乎 11.4.0–11.15.0 + Play 11.13.0，切 libxposed API 102 + 独立设置 App + DexKit 云配；**未修复 `FullScreen.java`，无分享反追踪** |
| `Piracola/Zhiliao` | 持续提交至 2026-11-08 | 新增 `AntiTracking`（剪贴板/Intent 去参 + 本地 ZXing 二维码 + 分享回执/Za 拦截）与联投开屏/浮窗广告拦截；其 `FullScreen` 仅拦 4 处 `ClearScreenToolBarView.enterClearScreen()`，在 11.14.0 上漏掉核心默认全屏类且部分方法名已混淆失效 |
| `starreeze/Zhiliao` | BetterZhiliao `0.2`（2026-11-10） | 新增盐选过滤 `PremiumFilter`、悬窗/弹窗广告拦截 |
| `madokatext/Zhiliao` | 更新至 2026-11-12 | 解锁回答/文章全文复制，修复滚动时选择菜单闪烁 |

## 2. 全部 20 项适配与增强明细（基于知乎 11.14.0 反编译实证）

| # | 模块文件 | 问题与现象 | 11.14.0 根因与修法 |
|---|---|---|---|
| 1 | `CustomFilter.java` | **实时高频异常刷屏**（`IllegalArgumentException: Expected receiver of type TextElement, but got HtmlTextElement`）且中断 SDUI 卡片过滤 | `HtmlTextElement` 与 `TextElement` 均为 `Element` 子类（各自含私有 `text` 字段）。新增 `HtmlTextElement` 反射与 `getElementText()` 分发，补齐 `extra/elements/type` 空安全，`"zvideo".equals(type)` 防 NPE |
| 2 | `Tag.java` | SDUI 卡片下非 `TextView` 子节点或空 `type` 潜在 `ClassCastException` / NPE | `card_onBindData` 增加 `extra/elements` 判空、`instanceof TextView` 与越界保护，`getType`/`getBackground` 增加 `type == null` 兜底 |
| 3 | `RedDot.java` | **严重误杀底栏刷新**（`BottomNavMenuItemView.a(int)` 与 `BottomNavMenuItemViewForIconOnly.a(int)` 已变成刷新文字/颜色/图标/padding 的方法）；`NotiUnreadCountKt.hasUnread` 已删 | 当 `BaseBottomNavMenuItemView.a(NavBadge)` 存在时禁止 Hook 子类 `a(int)`；将 `setNavBadge` 改为 `beforeHookedMethod` 置 `args[0]=null`，放行原方法主动隐藏数字/文字/红点三类角标；新增 `IUnreadCount$DefaultImpls.hasUnreadCount` 返回 `false` |
| 4 | `CommentAd.java` | **100% 静默失效**（`MorphAdHelper.resolveCommentAdParam` 已删除） | 保留旧版 Hook，新增 11.14.0 四重拦截：`ADPluginData.getPluginAsset()` 返回 `null`、`comment_for_v7.b.k.getPluginInfo()` 返回 `null`、`BaseCommentDynamicAdViewHolder` / `CommentDynamicAdViewHolderV70` 的 `a(CommentListAd)` 与 `AdPluginHolder.onBindData` 拦截并隐藏 `itemView`（GONE + 0×0） |
| 5 | `FeedAd.java` | `MorphAdHelper.resolve(Context, FeedAdvert, boolean, Boolean)` 已拆分为两个新方法，导致部分信息流/热榜广告漏网 | 保留原有全部 Hook 并加元素判空，补挂 `MorphAdHelper.resolveCommonAdParam(Context, FeedAdvert, boolean, boolean)`、`resolveHotAdParam(Context, FeedAdvert, int)` 返回 `false`；补充拦截首页顶部横幅广告位 `HeaderAdViewHolder`（`optimal.b`），同时保留搜索框 |
| 6 | `FeedTopHotBanner.java` | **100% 静默失效**且存在**误杀搜索框风险**（`FeedTopHotAutoJacksonDeserializer` 不再声明 `deserialize`，且 `FeedTopHot` 被 `TemplateHeaderHolder` 复用为顶部搜索框载体） | 仅当 `FeedTopHotAutoJacksonDeserializer` 自身声明 `deserialize`（旧版）时拦截反序列化；11.14.0+ 改为精准拦截 `HeaderAdViewHolder`（`optimal.b` 的 `e()` 与 `b$a$1.a(View, int)`），隐藏顶部推广横幅且完好保留顶部搜索栏 |
| 7 | `FullScreen.java` | **默认一直全屏 + 多容器清屏漏网**（11.14.0 全包共 5 套内容清屏链路：除旧短内容卡片从 `d$c` 漂移至 `c$c` 外，全文视图 `ContentMixPagerFragment` 打开即直接调 `connectauthor.clearscreen.c.e()` 强制隐藏状态栏与顶栏，另有 `MixShortContainer` / 纯 Hybrid / 单列表流 3 套链路） | 完整封堵全部 5 套内容清屏/全屏链路（保留视频全屏/电子书/相册等合法全屏）：① `short_container_feature...clearscreen.c` 的 `$c.invoke()` 与 `d()`；② `mix.module.connectauthor.clearscreen.c` 的 `e()`（默认进全屏）、`f()`（下滑进清屏）与 `$b.invoke()`（不拦 `g()` 退出）；③ `DefaultShortContainerFunctionCombine.isSupportClearScreen()`、`NewAnswerFragment.clearScreenEnable()`、`ArticleFragment.clearScreenEnable()` 返回 `false` + `mixshortcontainer.a.b` 的 `b()`/`$c.invoke()`；④ `SwitchPlugin.clearScreen("on")` + `ContentMixNextOnlyHybridFragment$e.a(true)`；⑤ `SingleListClearScreenPlugin.(RecyclerView,int,int)`（`dy > 0`）与 `h()`；⑥ 兼容旧版具名 `enterClearScreen()`。默认开启 `switch_fullscreen=true`（热生效） |
| 8 | `Article.java` | **100% 静默失效**（`ContentMixPagerFragment.c` 偏移为 `scenes`，真正 `type` 偏移至 `d`；且原版使用 `== "article"` 引用判等） | 检测到同时存在 `String c`、`String d` 及无参 `String o()`、`String p()` 时锁定字段 `d`，否则回退 `c`/`t`；修复为 `"article".equals(...)` 并增加 `fragment` 判空 |
| 9 | `SearchAd.java` | 漏掉搜索商业推广（`SearchTopTabsItemList` 已删，`commercialData` 迁入 `SearchRecommendQuery`） | 新增 `SearchRecommendQuery.commercialData` 反射，在响应反序列化后一并置 `null` |
| 10 | `HeadZoneBanner.java` | 漏掉新版热榜复数置顶（`FeedsHotListFragment2` 优先读 `RankFeedList.headZones`） | 同时反射 `RankFeedList.headZones` 与 `head_zone`，判空后一并置 `null` |
| 11 | `VIPBanner.java` | 漏掉盐选/知识会员卡（`MineTabFragment` 同时判断 `MoreVipData.isLegal()` 与 `MoreKVipData.isLegal()`） | 新增 Hook `com.zhihu.android.app.ui.fragment.more.mine.model.MoreKVipData.isLegal()` 返回 `false`，并为 `MoreVipData` 补判空 |
| 12 | `Horizontal.java` | `ActionSheetLayout` 回调列表字段已从 `z` 偏移到 `A`（当前 `z` 为 `boolean`），旧容器触发将抛类型转换异常 | 改为 `Helper.findFieldByType(ActionSheetLayout, List.class)` 动态定位（失败回退 `z`），遍历前加 `instanceof List` 防护 |
| 13 | `LiveButton.java` | **100% 静默失效**（`FeedsTabsFragment.mEntranceManger` 已删除，首页直播迁入顶部频道 `RecommendTabInfo.tabType == "live"`） | 保留旧版 `mEntranceManger` 兼容；新增 Hook `FeedsTabsFragment.updateTabs(List)`（兜底 `mTabLayoutDesignHelper.a(List)`），过滤 `tabType == "live"`，保持 Tab 与 ViewPager 索引同步 |
| 14 | `AutoRefresh.java` | `ui2.feed.a.*` 冷启预加载刷新拦截未命中（11.14.0 包名漂移至 `ui2.feed.b.*`） | 双包名扫描 `ui2.feed.a.` 与 `ui2.feed.b.`，精准命中 `b.c` (`FeedPreloadDataSource`) → `b.e` (`FeedRemoteDataSource`) → `b.g.f` (`nextUrl`) |
| 15 | `NextAnswer.java` | `View.setVisibility` 回调中误对 `param.args[0].getClass()`（`Integer`）做 `NextContentAnimationView_short.isAssignableFrom` 判断 | 修正为 `param.thisObject.getClass()` |
| 16 | `ShareClean.java`（新增）+ `Hooks.java` / `ZhihuPreference.java` / `preferences_zhihu.xml` | 分享与复制链接携带大量暴露身份与渠道的追踪参数（`utm_psn`、`utm_oi`（含账号 UID）、`utm_source`/`utm_medium`/`utm_campaign`/`utm_division`/`utm_content`/`utm_id`、`share_code`、`share_from`、`s_s_i`/`s_r` 等），且分享卡片二维码经 `api.zhihu.com/image_share/qrcode` 强制缩为带追踪的 `s.zhihu.com` 短链 | 新增六层纵深净化防线（`switch_shareclean` 默认开启、热生效）：① `UtmUtils.composeUtmSourceSuffix`（3 重载）与 `composeUtmQuery` 源头返回干净链接；② `ShareCoreHelper`（`sharecore.j.g` / 兼容 `v.o`）静态拼参方法剥除追踪参数，同时阻断分享回执上报（`a(Intent,Uri)`/`c(String)`/`d(String)` 及 `SharePortalHandlerImpl.handleReport`）；③ `ShareUnifyDispather`（`app.share.d` 及内部类）就地清洗 `ShareUnifyInfo.data` 的 `url`、`content`、`pictureShareUrl`；④ `ClipboardManager.setPrimaryClip` 与 `Intent` `EXTRA_TEXT`/`PARAM_COPY_LINK` 系统文本级兜底（先展开 `link/s.zhihu.com?target=` 再剥全部 `utm_*` 与追踪参数，保留 `q`/`comment_id`/`#anchor`）；⑤ 微信 `WXMediaMessage$Builder.toBundle`、QQ/QZone `Tencent.shareToQQ`/`shareToQzone`、微博 `WeiboMultiMessage.writeToBundle` 三大 SDK 出口净化；⑥ 引入 `com.google.zxing:core:3.5.4`，在 `ZHDraweeView.setImageURI(String)` 本地生成干净二维码（复用时擦除背景与 hierarchy，异常时降级净化 `content` 参数） |
| 17 | `CopyUnlock.java` + `SelectionMenuScrollGuard.java` + `assets/copy_unlock.js`（新增，融合自 `madokatext/Zhiliao`） | 回答/文章正文禁止选中复制或被拦截选择菜单，滚动页面时悬浮选择工具栏持续闪烁 | `switch_copy_unlock`（默认开启、热生效）：同时适配系统 WebView（`WebViewClientWrapper`）与 X5 WebView（`mercury.web.x5.f` + `mercury.web.x5.c` `X5SelectionInterfaceImp`），注入 `copy_unlock.js` 解除 `user-select` / `copy` / `selectstart` 限制，在 `ActionMode` 补充「复制」「全选正文」「复制全文」菜单项；配合 `SelectionMenuScrollGuard` 在滚动期间暂挂悬浮 `ActionMode` 刷新与重排，彻底消除滚动闪烁并保留选区 |
| 18 | `PremiumFilter.java` + `PremiumFilterPolicy.java` + `PremiumListContinuation.java` + `PremiumBrowserContinuation.java`（新增，融合自 `starreeze/Zhiliao`） | 推荐流、问题回答列表与回答连续浏览流中混杂大量盐选/会员付费截断回答，且简单过滤空整页会导致列表卡死或误判到底 | 经知乎 11.14.0 全量 47/47 类/字段/方法核实，新增三项独立开关（`switch_filter_paid_recommend` / `switch_filter_paid_question` / `switch_filter_paid_browser`，均默认开启、热生效）：按 `Answer.businessType=="paid"` / `labelInfo.text=="选自盐选专栏"` 与 `ShortContent(contentType=="answer" && businessType=="paid")` 精准过滤，并在整页过滤清空时自动向后续翻（上限 3 次，随后首页/问题页弹 Snackbar「本页盐选回答已过滤 · 继续加载」），不破坏主动点开的回答 |
| 19 | `FloatingAd.java`（新增，融合 `starreeze` + `Piracola` 并补齐 11.14.0 实证） | 首页/二屏浮层图片弹窗、右下角悬浮彩蛋、推荐页彩蛋与推广视频结束后右侧广告挂件 | `switch_floatad`（默认开启、热生效）：① `AdFloat.lambda$onHostResume$0$AdFloat(Boolean)` 与 `AdFloatSecond.lambda$checkShowFloatSecond$0$AdFloatSecond(Boolean)` 置 `FALSE`（保留原生无图分支释放冷启等待器 `d.a(0)`，防卡首页）；② 补齐拦截 `AdEgg.lambda$onHostResume$0$AdEgg` + `AdEgg.show()` 与 `AdFeedEggManager.a(Boolean)`/`b()`/`e()`；③ `AdFloatVideo.endVideo(int)` 直接触发原生 `remove()` 清除挂件与计时器 |
| 20 | `PopupAd.java`（新增，融合 `starreeze` 并补齐搜索透明视频） | 冷启/热启覆盖首页及搜索页的透明视频全屏弹窗广告（`AdAlphaVideoActivity`） | `switch_popupad`（默认开启、热生效）：拦截 `AdFloatVideo.startAlphaVideo()` 并主动调用 `com.zhihu.android.ad.utils.d.a(0)` 释放首页启动等待器；同步拦截 `AdSearchFloatVideo.tryToStartVideo()`（返回 `false`）与 `startAlphaVideo()` |

此外，`app/build.gradle` 增加无 Dobby submodule 时的预编译 `jniLibs` 支持（自动从上游原包提取 `arm64-v8a` / `armeabi-v7a` 的 `libzhiliao.so`，保留 100% native 能力且零 NDK 编译依赖）与 `com.google.zxing:core:3.5.4` 依赖；`gradle.properties` 升版至 `26.02.03-adapt3` (`202602033`)；`build-src.sh` 已切换为 `--daemon` 原地构建并自动探测相邻 `../fuckmyphone-cache/{forks,cache}`。单测共 **39/39** 全绿通过（原有 27 项 `HookTest` + 8 项 `ShareCleanTest` + 4 项 `PremiumFilterTest`）；全部新增目标类/字段/方法经知乎 11.14.0 全量 18 个 DEX 静态核验 100% 命中。

## 3. 构建与校验

```sh
sh upstream-derived/zhihu-zhiliao/build-src.sh
```

## 4. 签名与首次换签说明

- **自有签名**：`shared/signing/zhiliao-adapt.keystore`（alias/storepass/keypass 均为 `zhiliao`，SHA-256 `B7:DC:D7:F9:30:12:D4:7D:D3:87:93:A6:03:2F:63:D8:00:6C:A0:17:E9:E8:99:50:0D:5C:EC:80:69:F3:14:D0`）。
- **首次从官方原版切换**：机上官方原版签名为原作者私钥 `33:1B:D3:5B:...`，签名不同无法直接 `adb install -r`，首次需先卸载原版 `com.shatyuka.zhiliao` 再安装补丁版，并在 Vector 重新勾选 `com.zhihu.android` 作用域。
- **配置不会丢失**：知了所有偏好开关均保存在知乎宿主私有目录 `/data/user/0/com.zhihu.android/shared_prefs/zhiliao_preferences.xml`，卸载重装知了模块本身不会丢失任何设置；后续补丁更新同签即可直接 `adb install -r`。
- **设备安全红线**：严禁未经用户明确授权执行卸载/安装；安装须满足屏幕已解锁、用户在场、仅用 `adb install`。
