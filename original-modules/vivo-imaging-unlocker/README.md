# VivoImagingUnlocker（OriginOS 影像全解封）

> 原创轻量 **libxposed API 102** 模块（纯用户态 App 进程，**零 `system_server` 作用域**，免重启手机），基于 vivo X Fold6（`PD2545` / OriginOS 7）实机 ODM/HAL 元数据与原厂相机/相册反编译审计，精准解封全部**硬件已支持、仅被机型软件门禁屏蔽**的影像特性，并严格排除硬件缺失项与负向/付费开关。

## 1. 基本信息

| 项目 | 值 |
|---|---|
| 模块名称 | OriginOS 影像全解封（VivoImagingUnlocker） |
| 包名 | `dev.ganvivo.imagingunlocker` |
| 当前版本 | `0.1.2`（`versionCode=3`） |
| 作用域（仅 2 个 App） | `com.android.camera`、`com.vivo.gallery`（**绝不勾选系统框架**） |
| 签名 Keystore | `shared/signing/vivoimagingunlocker.keystore` |
| 日志标签 | `VivoImagingUnlocker`（仅 logcat，零设备临时文件） |
| 开关存储 | `Settings.Global`（默认全开，零设备文件，划掉后台重开相机/相册即生效） |

## 2. X Fold6（PD2545）硬件实测核验边界

在动代码前已对实机 `/odm/etc/camera/*`、`dumpsys media.camera`、`/vendor/etc/media_profiles_V1_0.xml` 与实机 `VivoCamera.apk`（452 MB）/ `VivoGallery.apk`（295 MB）完成逐项核对：

- **硬件原生就绪（予以解封）**：
  - 后置三摄：`S5KHP9`（200MP 主摄，含 `MTK_SEAMLESS_FEATURE_SENSOR_SCENARIO_DCG_AP_MERGE_2EXP_BAYER` 硬件 DCG HDR、`MTK_SENSOR_SCENARIO_8K`、`3840x2160@120` 高帧配置）+ `IMX885`（3x 长焦 `Tele3xLong`）+ `S5KJN1`（超广角，与主摄具备 `stereo_setting.json` 双摄标定）；
  - 独立算法与编解码：`/odm/etc/camera/VideoLogLUT.cube` 原生存在、`init.svc.dolbycodec2=running`（杜比视界编码服务运行中）、HAL 元数据自带 `SupportStarrySkyPortrait`；
  - 前置双 `OV32D`：具备 `CUSTOM_CAMERA_SCENARIO_REMOSAIC`（32MP 高像素）；
  - 全部解封水印均已核实在本机 APK `assets/` 内自带完整渲染资产。
- **硬件/APK 缺失或负向开关（严格排除、绝不强开）**：
  - `V3+ / VS1` 独立影像芯片（`persist.vendor.vivo.imagingic.ver` 为空）：`displayICConfig` / `isSupportDisplayIC` 保持原厂 `false`；
  - 非本机物理镜头名（`Tele3P5x` / `Tele2P5x`）：绝不篡改 `isSupportCameraType`；
  - 前置 4K 录像：`OV32D` 实测 HAL 最大流宽为 `2560` 且 `media_profiles` `cameraId=1` 上限 `1080p@30`，保持 `frontCameraRecordMaxSize=1080`；
  - **PD2545 Fold APK（`16.2.1.312`）未编入的类、模块与枚举（`0.1.2` 全量清理）**：
    - `isSupportUsbHandle`：启动阶段 `AdditionManager.configGlobalAddition()` 反射创建 `UsbHandleDeviceAddition`（Fold APK 已裁剪该包，`0` 个类），强开会导致每次冷启动/三方调起相机必现 `ClassNotFoundException` 闪退；
    - `isSupportBirdFlowerDetect`：`PhotoFunctionApiImpl` / `AiAgentFunctionApiImpl` 会加载已被裁剪的 `BirdFlowerEnableAddition` 与 `BirdFlowerBlurUI`；
    - `getExternalTeleVersion=2`：实机原厂已对 10 个模式开放 `Tele3xLongExternal`，但强升 `2` 会令 `StagePhotoFunctionApiImpl_Fold`、`StageVideoFunctionApiImpl_Fold` 等尝试反射已裁剪的 `ExternalTeleSelectGuideAdditionUI`；
    - `humanities`、`tilt_shift`、`spatial_photo`、`spatial_video`：四个独立模式包与对应 `FunctionApiImpl` 均未编入 Fold DEX，`ServiceManager.getFunctionApi()` 返回 `null` 会导致切换模式 NPE；
    - `ATTITUDE_PHOTO` / `HUMANITIES_SIMPLE_BORDER_IQOO` 水印 ID：不在 `WMTmplID` 枚举中，`WMTmplID.valueOf()` 会抛 `IllegalArgumentException`；
    - `sceneryConfiguration`：PD2545 原厂已是 `V5`（原生自带 `isSupportSceneryPro`、`isSupportAdvancedRaw`、`isSupportMovieSize`、`isSupportForceOpenTripodMode`），不再降级回 `V4`。
  - 相册负向/付费/降级开关：`100054`（AIGC 付费）、`100057`（强制 AI 编辑水印，已核实 `ov.c` 控制 `settings_default_AIEditorMark`）、`100026`（减弱动效）、`100021`（跳过最佳人像算法）、`100014`（温升体验降频）、`100070`（低端隐藏 4K 动图提示）、`500014`（默认动效）；
  - 相册当前固件不可用或已下线开关：
    - `500021`（相册 AI Agent 2.0 / 灵感修图「AI 助手大模型」）：原厂仅放行国内 **vivo X500 / X500 Pro / X500 Pro Max**（`PD2609` / `PD2608` / `PD2602`）；X Fold6 当前固件同时受限于三道硬门槛：① `on-device-ai.vivo.com.cn/deploy/get` 按 `mdName` 白名单对 `algo_agent_photo_edit` / `algo_agent_vg_common_0_6B` 返回空数组；② 本机缺 `/vendor/camera3rd/nti/model.json` 模型安装注册表；③ 本机 `/system/app/Vivo3rdAlgoService/Vivo3rdAlgoService.apk` 与 `/vendor/lib64/libvivo.vas.*.so` 均未编入 `agent-engine` / `agent-seedlpr` 服务端后端（原生「相册 Agent 搜索 `100065`」本身就在 X Fold6 白名单内，不受影响）；
    - `100060`（五官认证照）：实机 `VivoGallery.apk` 中 `ov.i.a()` 查完开关后直接写死 `return false`，官方已下线入口。

## 3. 解封清单与 7 组独立开关

全部开关默认开启（`1`），可在控制面板（授权 `WRITE_SECURE_SETTINGS` 后直切）或 `settings put global <key> 0/1` 独立启停：

| 分组 | Settings.Global Key | 作用域 | 解封内容 |
|---|---|---|---|
| 1. 相机全系限定水印 | `ganvivo_img_cam_watermark` | `com.android.camera` | 原生 27 款基础上追加 APK 与 `WMTmplID` 均已核实的 17 款水印（`LIVE_4K`、2026 迪士尼五大联名、2025 迪士尼/疯狂动物城、罗小黑、周杰伦《晴天》、iQOO 定制 4 款、S 系列柔光环 3 款、印度婚礼）+ 落日/胶片水印 |
| 2. 大师影调与电影色彩 | `ganvivo_img_cam_humanities` | `com.android.camera` | 后置人像补齐「光影人像 `portrait_shadow`」、专业模式补齐 `STYLE_ADVANCE_V1`（富士 NC）、风光保留原厂 V4 与 Remosaic 分支、CCVB LUT v3、电影人像 LUT v7、ARRI 视频胶片与多风格、人像 EIS 与风光/快摄 ISO 扩展 |
| 3. 专业视频 LOG / DCG HDR | `ganvivo_img_cam_pro_video` | `com.android.camera` | 专业模式 V4、专业视频 LOG V2 + HDR 下 LUT 监看 + 三摄 SAT 切换、DCG HDR（`V23_1→V23_2`）、4K120 杜比/LOG、APV LOG 编码、高帧率 ISO 扩展、RAW 保存模式、4K60 录像切镜、延时 4K SAT、视频虚化美颜同开、音频空间降噪与主摄 8K |
| 4. 星空人像 / 艺术月亮 / AI 动态照片 | `ganvivo_img_cam_photo_ai` | `com.android.camera` | 艺术月亮、星空人像、烟花人像、AI 动态照片（P3 色域 + XDR + 5 帧抓拍）、前置 32MP 人像高像素、前置夜景推荐与圆环变焦、长焦画中画与全模式等效焦距、抓拍 V9（保留原厂风光 `V5` Pro/RAW/三脚架） |
| 5. 25MP 高解析融合 | `ganvivo_img_cam_experimental` | `com.android.camera` | 拍照与风光模式开放 25MP 融合输出（独立开关，异常可一键单关；已排除未编入 Fold APK 的空间相机） |
| 6. 相册核心开关 28 项 | `ganvivo_img_gal_switches` | `com.vivo.gallery` | `CommonSwitchDataManager` 精准放行 28 项正向能力：全量 BIT 影调（`500017` 大师日光/大师夜景/理光正负片/富士 CC&NC/人文银盐）、晴天影调与拼图音乐（`500022/500023`）、LOG 监看（`100063`）、杜比视界编辑（`100033`）、原画质（`100051`）、AI 构图/风格（`100058/100068`）、定制美颜/一键换妆（`100055/100003`）、去摩尔纹/炫光减弱/证照隐私（`100009/500005/500018`）、空间视效 3D/4D（`100067/100069`）、动态贴纸/描边/Live 涂鸦（`100066/100071/100072`）等 |
| 7. 相册 7.0 全系限定水印 | `ganvivo_img_gal_watermarks` | `com.vivo.gallery` | `WatermarkTemplatesUtils7` 解除机型白名单与时间过期限制，解封蔡司蓝标内嵌（`BLUE_ZEISS_INSIDE_PHOTO`）、迪士尼 2026 五款、迪士尼 2025、`LIVE_4K`，并自动合入本机相册内置的罗小黑、周杰伦《晴天》、CMF、iQOO 参数及海外限定模板 |

## 4. 原厂相册（`com.vivo.gallery`）功能入口速查

相册能力由总控面板（桌面打开 **OriginOS 影像全解封**）底部第 6、7 两个开关控制；以下入口均已对照本机 `VivoGallery.apk`（`11.0.6.9`）反编译核实：

| 相册内操作路径 | 解封功能（SwitchCode） | 触发门槛 / 备注 |
|---|---|---|
| **单图 → 编辑 → 滤镜 / 影调** | 全量 BIT 大师影调（`500017`）<br>周杰伦《晴天》影调（`500022`） | 解锁 X500 系列独占的大师日光、大师夜景、理光正/负片、冷白、富士 CC/NC、人文银盐、《晴天》 |
| **单图 → 编辑 → 水印 / 边框** | 7.0 全系限定与跨系列水印（开关 7 + `500001`/`100028`） | **品牌栏**：蔡司蓝标内嵌（`BLUE_ZEISS_INSIDE_PHOTO`）、4K LivePhoto、S60 CMF、iQOO 参数与定制边框<br>**联名栏**（已解时间过期限制）：2026 迪士尼五款（米奇/朱迪/布鲁托/奇奇蒂蒂/唐老鸭）、2025 迪士尼/疯狂动物城、罗小黑、周杰伦《晴天》边框<br>**旅拍栏**：马来西亚 2026、Wonderful Indonesia |
| **单图 → 编辑 → 裁剪 / AI 修图** | AI 构图（`100058`） | 源码硬门槛：图片像素 **≥ 1000 万**，且宽高比在 `1:3 ~ 3:1` 之间才出现 |
| **单图 → 上滑推荐卡片 / 编辑** | AI 风格（`100068`） | 预览页推荐卡片及编辑页 AI 风格入口 |
| **人像照片 → 编辑 → 人像美颜** | 定制美颜（`100055`）<br>一键换妆（`100003`） | 需检测到清晰正脸（人脸框 > 75px、侧脸角 ≤ 50°），可做参考图妆容迁移 |
| **单图 → 编辑 → AI 修复 / 消除** | 去摩尔纹（`100009`）<br>炫光减弱（`500005`） | 拍屏幕条纹用去摩尔纹；逆光鬼影用炫光减弱 |
| **证件照 → 预览提示 / 编辑 → 马赛克** | 证照隐私保护（`500018`） | 打开身份证/银行卡等证件图时自动提供隐私打码入口 |
| **单图 / LivePhoto → 编辑 → 贴纸 / 涂鸦** | 动态贴纸（`100066`）<br>贴纸描边编辑（`100071`）<br>Live 涂鸦文字及新素材（`100072`） | 静态图支持动态贴纸与自定义贴纸描边；LivePhoto 编辑支持直接叠涂鸦与文字 |
| **单图预览页（非视频/非截屏）** | 空间视效 3D / 4D（`100067` / `100069`） | 源码硬门槛：不能是视频 / DNG / 截屏 / 全景 / 拼图 / 超级文档，且分辨率 **≥ 900×1920**、宽高比 `0.4 ~ 2.5` 才显示入口 |
| **多选照片 → 创作 → 拼图** | 拼图 - 周杰伦《晴天》联名音乐（`500023`） | 拼图配乐列表内新增《晴天》联名音乐 |
| **动态照片（LivePhoto）→ 编辑** | LivePhoto 音频降噪（`500013`）<br>LivePhoto 编辑 / 2 秒动图（`100023` / `100032`） | 需带音轨的动态照片，进入动态照片编辑栏可见音频降噪 |
| **相册右上角「⋮」→ 设置 & 播视频** | LOG 还原监看方式（`100063`）<br>杜比视界编辑与渲染（`100033`）<br>舞台原声降噪（`100044`） | LOG 监看在相册设置与 LOG 视频播放页；杜比视界在播放/剪辑杜比视频时生效；舞台降噪仅对相机舞台模式视频生效 |
| **底层无独立按钮项** | 200MP 原画质编辑保存（`100051`）<br>蓝牙/USB 摄影手柄翻页（`100064`） | 编辑高像素图片时保留原画质；连外设手柄后在相册直接控图 |

## 5. 构建与安装

```sh
sh original-modules/vivo-imaging-unlocker/build.sh
```

产物输出至 `original-modules/vivo-imaging-unlocker/dist/VivoImagingUnlocker-0.1.2.apk`（不入库）。安装后在 LSPosed 仅勾选「相机」与「相册」，划掉后台重开即可，**无需重启手机**。
