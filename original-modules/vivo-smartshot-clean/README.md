# VivoSmartShotClean — OriginOS 7 纯净三指截屏

> ⚠️ **已并入 `vivo-workbench`（单元 6 `SmartShotCleanHooks`）——本目录仅作历史台账，不要在此改代码。**
> 现行实现在 [`original-modules/vivo-workbench/`](../vivo-workbench/README.md)（workbench 内为精简重写版，`171` 行）；设备侧从未安装本独立包。
> 下方内容为并入前的原始记录。

针对 OriginOS 7 超级截屏（`com.vivo.smartshot`）三指长按唤醒区域截屏频繁误产出“一条线”的轻量级运行时修复模块（**libxposed API 102**，仅作用域 `com.vivo.smartshot`，零混淆依赖，免重启生效）。

## 问题根因（已基于本机 V7.1.6.5 / V7.1.9.0 与 `com.vivo.upslide` 实证）

1. `com.vivo.upslide` 的 `GlobalGestureThreeFlingerDetector` 在三指静止长按 600ms（允许每指位移 ≤ 25px）后，将 **600ms 前刚落屏瞬间**最靠上手指的 `minY` 与输入监控 `token` 打包为 `action_intent="launch_area_shot_tip"` 发送给 `com.vivo.smartshot/.ui.service.MainFloatWindowService`。
2. `MainFloatWindowService` 创建全屏遮罩 `AreaRectShotTipView`（`TITLE_AREA_RECT_TIP_VIEW`），在手指位置挖出一条默认高度为 `area_shot_gesture_default_height = 3dp`（本机内屏约 9px / 外屏约 10px）的横条，并通过 `requestTouchFromGestureOrMonitor` 接管尚未抬起的三指触摸流。
3. 随后四个缺陷叠加触发“一条线”：
   - **0 像素容差判定**：`AreaRectShotTipViewManager.onLongPressUp`（V7.1.9.0 为 `com.vivo.smartshot.manager.l.d(Rect)`）仅在 `top == initTop && bottom == initBottom` 时走无预设框唤醒 `c(null)`；只要偏差 ≥ 1px 即走 `c(rect)` 把细条直接传给 `AreaShotService`。
   - **无 TouchSlop 死区**：`AreaRectShotTipView.onTouchEvent()` 对 `ACTION_MOVE` 未设移动防抖死区（类内 `8dp` 阈值仅用于隐藏提示文案），约 1 秒延迟后手指自然漂移 ≥ 1px 或抬手微颤即改写 `rect`。
   - **三指非同步离屏切指针**：`ACTION_POINTER_UP` 为空实现，最靠上手指先离屏后下一帧 `ACTION_MOVE` 会切到另一根较低手指导致选区跳变。
   - **下游无最小高度校验**：`area_shot_min_area_length = 1px`，`PatternShotView.setStartRect` 原样接纳并锁为初始选区。

## 实现方案（零混淆、跨版本稳健）

仅 Hook `com.vivo.smartshot` 进程内两个公开的 Android `Service.onStartCommand` 方法：

1. **`com.vivo.smartshot.ui.service.MainFloatWindowService.onStartCommand(Intent, int, int)`**
   - 当开关开启且 `action_intent == "launch_area_shot_tip"` 时，将其改写为原生的 `"launch_area_shot"`，并移除 `coordinate` 与 `token`。
   - 放行原方法执行全部前置守卫（锁屏、息屏、禁止截屏、重复触发、存储空间检查），走原生 `BaseFunction.AREA_SHOT` 启动无预设框的 `AreaShotService`（`enterFlag = 1`），并由原逻辑自动 `stopSelf()`。
2. **`com.vivo.smartshot.areashot.AreaShotService.onStartCommand(Intent, int, int)`**
   - 在由上述改写触发的 1500ms 窗口内，补齐原版 `Vibrator.vibratorPro(9151)` 线性马达短震反馈（仅当 `persist.vivo.support.lra == 1`）。

不影响三指下滑全屏截屏（走 `ScreenshotHelper`）、三指上滑分屏、长截屏、录屏及控制中心/侧边栏入口。

## 构建与校验

```sh
sh original-modules/vivo-smartshot-clean/build.sh
```

- 产物：`original-modules/vivo-smartshot-clean/dist/VivoSmartShotClean-0.1.0.apk`（不入库）
- 签名：`shared/signing/vivosmartshotclean.keystore`（入库以保证跨机同签）
- 打包格式：pure modern libxposed API 102（`META-INF/xposed/{module.prop,java_init.list,scope.list}`，无 `assets/xposed_init`）

## 使用与验证

1. 按设备红线在屏幕解锁且用户在场时安装 APK。
2. 在 LSPosed 管理器中启用 **纯净三指截屏**，勾选作用域 **`com.vivo.smartshot`**（**无需**勾选系统框架，**无需**重启手机）。
3. 任意页面三指长按 600ms，确认：
   - 跳过 3dp 白线提示窗，震动一下并直接进入干净无预设框的区域截屏界面；
   - `adb logcat -d -s VivoSmartShotClean` 出现：
     - `VivoSmartShotClean 0.1.0 loaded process=com.vivo.smartshot systemServer=false`
     - `VivoSmartShotClean ready hooks=2`
     - `Clean wake: launch_area_shot_tip(coords=1) -> launch_area_shot`

## 免重启临时开关

```sh
adb shell settings put global ganvivo_smartshot_clean_wake 0   # 临时恢复原厂行为
adb shell settings put global ganvivo_smartshot_clean_wake 1   # 重新开启纯粹唤醒（默认）
```
