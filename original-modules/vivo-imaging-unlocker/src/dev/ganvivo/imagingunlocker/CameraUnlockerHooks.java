package dev.ganvivo.imagingunlocker;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * vivo 原厂相机（com.android.camera）软件门禁全解封。
 *
 * 严格遵循「仅解封硬件支持项」原则（基于 X Fold6 PD2545 实机 ODM/HAL 审计）：
 *  - 已确认硬件：后置 S5KHP9 200MP 主摄（含 DCG HDR / 8K30 / 4K120）+ IMX885 3x 长焦
 *    + S5KJN1 超广角（主摄+超广角双摄立体标定）+ 原生 VideoLogLUT.cube + 运行中 dolbycodec2；
 *    前置双 OV32D（支持 32MP Remosaic，但 HAL 最大流宽 2560，不支持 4K 录像）。
 *  - 明确排除硬件缺失项：V3+/VS1 独立影像芯片（displayICConfig / isSupportDisplayIC 保持原厂 false）、
 *    非本机物理镜头名（Tele3P5x / Tele2P5x 绝不强开）、前置 4K（超出 OV32D 2560 流宽）。
 */
final class CameraUnlockerHooks {

    /**
     * 已逐一核实存在于实机 VivoCamera.apk/assets/ 的隐藏/限定水印模板 ID（+20 款）。
     */
    private static final String[] EXTRA_CAMERA_WATERMARKS = new String[] {
            "LIVE_4K",
            // 2026 迪士尼五大联名
            "DISNEY_MICKEY_PHOTO_2026",
            "DISNEY_JUDY_PHOTO_2026",
            "DISNEY_PLUTO_PHOTO_2026",
            "DISNEY_CHIP_DALE_PHOTO_2026",
            "DISNEY_DONALD_DUCK_PHOTO_2026",
            // 2025 迪士尼/疯狂动物城联名
            "DISENP_PHOTO",
            // 罗小黑 & 周杰伦《晴天》联名
            "BORDER_PHOTO_LUOXIAOHEI",
            "BORDER_PHOTO_SKY",
            // iQOO 定制系列
            "BORDER_PHOTO_IQOO",
            "BRAND_PHOTO_IQOO",
            "BORDER_ZEISS_TOP_IQOO",
            "MASTER_PHOTO_IQOO",
            "HUMANITIES_SIMPLE_BORDER_IQOO",
            // S 系列柔光环水印
            "BORDER_PHOTO_AURALIGHT",
            "MASTER_PHOTO_AURALIGHT",
            "FEATURE_PHOTO_AURALIGHT",
            // 创意限定
            "ATTITUDE_PHOTO",
            "BORDER_INDIA_WEDDING"
    };

    private static final Set<String> REAR_LENS_TYPES = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList("SAT", "Wide", "Tele3xLong", "Master")));

    private CameraUnlockerHooks() {
    }

    static int install(XposedModule module, ClassLoader cl) {
        Class<?> cfgClass = resolveFeatureConfigClass(cl);
        if (cfgClass == null) {
            Logx.w("Camera: FeatureConfig class not found");
            return 0;
        }
        Logx.i("Camera: target FeatureConfig = " + cfgClass.getName());

        int count = 0;

        // ============================================================
        // 1. 相机全系联名 & 限定水印
        // ============================================================
        count += hookMethod(module, cfgClass, "supportWatermarkTmpl", new Class<?>[0],
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object orig = chain.proceed();
                        if (!FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_WATERMARK)) {
                            return orig;
                        }
                        LinkedHashSet<String> merged = new LinkedHashSet<String>();
                        if (orig instanceof String[]) {
                            String[] arr = (String[]) orig;
                            for (String s : arr) {
                                if (s != null && !"DEFAULT_VIDEO".equals(s)) {
                                    merged.add(s);
                                }
                            }
                        }
                        for (String extra : EXTRA_CAMERA_WATERMARKS) {
                            merged.add(extra);
                        }
                        merged.add("DEFAULT_VIDEO");
                        return merged.toArray(new String[0]);
                    }
                });

        count += hookBoolTrue(module, cfgClass, "isSupportWatermarkTmplSunset",
                FeatureSwitches.KEY_CAM_WATERMARK);
        count += hookBoolTrue(module, cfgClass, "isSupportFilmWatermark",
                FeatureSwitches.KEY_CAM_WATERMARK);

        // ============================================================
        // 2. 人文街拍相机 V3 + 移轴 V2 + 全套大师影调/风格
        // ============================================================
        count += hookMethod(module, cfgClass, "isSupportModule",
                new Class<?>[] { boolean.class, String.class },
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        boolean isFront = ((Boolean) chain.getArg(0)).booleanValue();
                        String mod = (String) chain.getArg(1);
                        if (!isFront && mod != null) {
                            if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_HUMANITIES)
                                    && ("humanities".equals(mod) || "tilt_shift".equals(mod))) {
                                return Boolean.TRUE;
                            }
                            if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_EXPERIMENTAL)
                                    && ("spatial_photo".equals(mod) || "spatial_video".equals(mod))) {
                                return Boolean.TRUE;
                            }
                        }
                        return chain.proceed();
                    }
                });

        count += hookMethod(module, cfgClass, "isModuleSupportCameraType",
                new Class<?>[] { boolean.class, String.class, String.class },
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        boolean isFront = ((Boolean) chain.getArg(0)).booleanValue();
                        String mod = (String) chain.getArg(1);
                        String camType = (String) chain.getArg(2);
                        if (!isFront && mod != null && camType != null) {
                            if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_HUMANITIES)
                                    && ("humanities".equals(mod) || "tilt_shift".equals(mod))
                                    && REAR_LENS_TYPES.contains(camType)) {
                                return Boolean.TRUE;
                            }
                            if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_EXPERIMENTAL)
                                    && ("spatial_photo".equals(mod) || "spatial_video".equals(mod))
                                    && ("Master".equals(camType) || "Wide".equals(camType))) {
                                return Boolean.TRUE;
                            }
                        }
                        return chain.proceed();
                    }
                });

        count += hookMethod(module, cfgClass, "getNewMoreModuleOrder", new Class<?>[0],
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object orig = chain.proceed();
                        if (!FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_HUMANITIES)
                                || !(orig instanceof String)) {
                            return orig;
                        }
                        String s = (String) orig;
                        if (!s.contains("humanities")) {
                            return "humanities," + s;
                        }
                        return s;
                    }
                });

        count += hookIntConst(module, cfgClass, "getHumanitiesVersion", 3,
                FeatureSwitches.KEY_CAM_HUMANITIES);

        count += hookMethod(module, cfgClass, "isSupportColorfulButton",
                new Class<?>[] { boolean.class, String.class },
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_HUMANITIES)) {
                            boolean isFront = ((Boolean) chain.getArg(0)).booleanValue();
                            String mod = (String) chain.getArg(1);
                            if ("humanities".equals(mod)) {
                                return Boolean.valueOf(!isFront);
                            }
                        }
                        return chain.proceed();
                    }
                });

        count += hookBoolTrue(module, cfgClass, "isHumanitiesColorfulFilter",
                FeatureSwitches.KEY_CAM_HUMANITIES);
        count += hookBoolTrue(module, cfgClass, "isHumanitiesSupportFilmColorStyle",
                FeatureSwitches.KEY_CAM_HUMANITIES);
        count += hookBoolTrue(module, cfgClass, "isSupportHumanitySnapFocus",
                FeatureSwitches.KEY_CAM_HUMANITIES);

        count += hookStringPredicateTrue(module, cfgClass, "isSupportFilterAndStyleIconChange",
                FeatureSwitches.KEY_CAM_HUMANITIES, "humanities", "video");
        count += hookStringPredicateTrue(module, cfgClass, "isSupportQuickVideoRecord",
                FeatureSwitches.KEY_CAM_HUMANITIES, "humanities");
        count += hookStringPredicateTrue(module, cfgClass, "isSupportPhotoEis",
                FeatureSwitches.KEY_CAM_HUMANITIES, "humanities", "portrait");
        count += hookStringPredicateTrue(module, cfgClass, "isSupportIsoExtend",
                FeatureSwitches.KEY_CAM_HUMANITIES, "humanities", "scenery", "video_fast");

        count += hookMethod(module, cfgClass, "isSupportPreviewReference",
                new Class<?>[] { boolean.class, String.class },
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_HUMANITIES)) {
                            String mod = (String) chain.getArg(1);
                            if ("humanities".equals(mod) || "video".equals(mod)) {
                                return Boolean.TRUE;
                            }
                        }
                        return chain.proceed();
                    }
                });

        count += hookMethod(module, cfgClass, "isNeedShowDistanceTips",
                new Class<?>[] { String.class, boolean.class },
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_HUMANITIES)) {
                            String mod = (String) chain.getArg(0);
                            boolean isFront = ((Boolean) chain.getArg(1)).booleanValue();
                            if (!isFront && "humanities".equals(mod)) {
                                return Boolean.TRUE;
                            }
                        }
                        return chain.proceed();
                    }
                });

        // 影调与滤镜列表升级：人像补齐「光影人像 portrait_shadow」，风光全量 BIT，专业模式补齐 STYLE_ADVANCE_V1
        count += hookMethod(module, cfgClass, "getStyleVersion",
                new Class<?>[] { String.class, boolean.class, String.class, Object[].class },
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        if (!FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_HUMANITIES)) {
                            return chain.proceed();
                        }
                        String mod = (String) chain.getArg(0);
                        boolean isFront = ((Boolean) chain.getArg(1)).booleanValue();
                        Object[] extra = (Object[]) chain.getArg(3);
                        Class<?> styleDb = Hooks.loadClassOrNull(
                                "com.android.camera.featureconfig.configuration.database.StyleDataBase", cl);
                        if (styleDb != null && mod != null) {
                            if ("portrait".equals(mod) || "ai_agent".equals(mod)) {
                                if (!isFront) {
                                    int flag = (extra != null && extra.length > 0 && extra[0] instanceof Integer)
                                            ? ((Integer) extra[0]).intValue() : -1;
                                    String fieldName = (flag == 5)
                                            ? "STYLE_HIGHT_RESOLUTION_X300U_FOR_BIT"
                                            : (flag == 7
                                                    ? "STYLE_BACK_V7_X300U_COLOR_STYLE_FOR_BIT_NO_FLASH"
                                                    : "STYLE_BACK_V7_X300U_COLOR_STYLE_FOR_BIT");
                                    ArrayList<String> list = copyStringListField(styleDb, fieldName);
                                    if (list != null) {
                                        if ("ai_agent".equals(mod)) {
                                            ArrayList<String> food = copyStringListField(styleDb, "STYLE_FOOD_STYLE_V2");
                                            if (food != null) {
                                                list.addAll(food);
                                            }
                                        }
                                        return list;
                                    }
                                }
                            } else if ("scenery".equals(mod)) {
                                ArrayList<String> list = copyStringListField(styleDb, "STYLE_SCENERY_V4");
                                if (list != null) {
                                    return list;
                                }
                            } else if ("advanced".equals(mod)) {
                                ArrayList<String> list = copyStringListField(styleDb, "STYLE_ADVANCE_V1");
                                if (list != null) {
                                    return list;
                                }
                            }
                        }
                        return chain.proceed();
                    }
                });

        count += hookIntConst(module, cfgClass, "getCCVBStyleLutVersion", 3,
                FeatureSwitches.KEY_CAM_HUMANITIES);

        count += hookMethod(module, cfgClass, "getMovieLutType",
                new Class<?>[] { String.class },
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_HUMANITIES)
                                && "movie_effect".equals(chain.getArg(0))) {
                            return Integer.valueOf(7);
                        }
                        return chain.proceed();
                    }
                });

        count += hookMethod(module, cfgClass, "getVideoFilmConfigList",
                new Class<?>[] { boolean.class, Object[].class },
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_HUMANITIES)
                                && !((Boolean) chain.getArg(0)).booleanValue()) {
                            Class<?> vfDb = Hooks.loadClassOrNull(
                                    "com.android.camera.featureconfig.configuration.database.VideoFilmDataBase", cl);
                            ArrayList<String> list = copyStringListField(vfDb, "video_film_list");
                            if (list != null) {
                                return list;
                            }
                        }
                        return chain.proceed();
                    }
                });

        count += hookBoolTrue(module, cfgClass, "isSupportVideoMultiStyle",
                FeatureSwitches.KEY_CAM_HUMANITIES);

        count += hookEnumReturn(module, cfgClass, "getTiltShiftConf",
                "com.android.camera.featureconfig.configuration.tiltShift.TiltShiftConfiguration",
                "V2", cl, FeatureSwitches.KEY_CAM_HUMANITIES);

        // ============================================================
        // 3. 专业视频 LOG / DCG HDR / 高阶 Pro & 录像能力
        // ============================================================
        count += hookIntConst(module, cfgClass, "getAdvancedModuleVersion", 4,
                FeatureSwitches.KEY_CAM_PRO_VIDEO);
        count += hookBoolTrue(module, cfgClass, "supportVideoAdvancedLogMode",
                FeatureSwitches.KEY_CAM_PRO_VIDEO);
        count += hookIntConst(module, cfgClass, "getAdvanceLogVersion", 2,
                FeatureSwitches.KEY_CAM_PRO_VIDEO);
        count += hookBoolTrue(module, cfgClass, "isSupportVideoLogLutOnHDR",
                FeatureSwitches.KEY_CAM_PRO_VIDEO);
        count += hookBoolTrue(module, cfgClass, "isSupportVideoLogSat",
                FeatureSwitches.KEY_CAM_PRO_VIDEO);
        count += hookBoolTrue(module, cfgClass, "isSupportRawSaveMode",
                FeatureSwitches.KEY_CAM_PRO_VIDEO);
        count += hookBoolTrue(module, cfgClass, "isSupportFastOpenDCGHDR",
                FeatureSwitches.KEY_CAM_PRO_VIDEO);
        count += hookBoolTrue(module, cfgClass, "isSupportLogEncoderInAPV",
                FeatureSwitches.KEY_CAM_PRO_VIDEO);
        count += hookBoolTrue(module, cfgClass, "isSupport4k120DolbyLog",
                FeatureSwitches.KEY_CAM_PRO_VIDEO);
        count += hookBoolTrue(module, cfgClass, "isSupportVideoMotionForSuperEis",
                FeatureSwitches.KEY_CAM_PRO_VIDEO);
        count += hookBoolTrue(module, cfgClass, "isSupportVideoNightSwitchMaster",
                FeatureSwitches.KEY_CAM_PRO_VIDEO);
        count += hookBoolTrue(module, cfgClass, "isSupportNormalVideoSuperAIHD",
                FeatureSwitches.KEY_CAM_PRO_VIDEO);

        count += hookMethod(module, cfgClass, "isSupportVideoAdvancedIsoExtend",
                new Class<?>[] { int.class, int.class },
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_PRO_VIDEO)) {
                            return Boolean.TRUE;
                        }
                        return chain.proceed();
                    }
                });

        // V23_1 -> V23_2：启用 VideoHdrConfiguration.isSupportAdvancedVideoDCGHDR = true
        count += hookEnumReturn(module, cfgClass, "getSupportedVideoEnhanceVer",
                "com.android.camera.featureconfig.configuration.videoEnhance.VideoEnhanceConfiguration$EnhanceVersion",
                "V23_2", cl, FeatureSwitches.KEY_CAM_PRO_VIDEO);

        count += hookMethod(module, cfgClass, "isSupportSwitchInVideoRecording",
                new Class<?>[] { boolean.class, int.class, int.class },
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_PRO_VIDEO)) {
                            return Boolean.TRUE;
                        }
                        return chain.proceed();
                    }
                });

        count += hookMethod(module, cfgClass, "isSupport4KSATForFastVideo",
                new Class<?>[] { boolean.class },
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_PRO_VIDEO)) {
                            boolean isFront = ((Boolean) chain.getArg(0)).booleanValue();
                            return Boolean.valueOf(!isFront);
                        }
                        return chain.proceed();
                    }
                });

        count += hookMethod(module, cfgClass, "isSupportVideoBlurAndBeauty",
                new Class<?>[] { boolean.class },
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_PRO_VIDEO)) {
                            return Boolean.TRUE;
                        }
                        return chain.proceed();
                    }
                });

        count += hookStringPredicateTrue(module, cfgClass, "isSupportAudioSprs",
                FeatureSwitches.KEY_CAM_PRO_VIDEO,
                "video", "movie_effect", "stage_video", "video_advanced");
        count += hookStringPredicateTrue(module, cfgClass, "isSupportVideoCaptureEnhanceModuleId",
                FeatureSwitches.KEY_CAM_PRO_VIDEO, "video", "stage_video");
        count += hookStringPredicateTrue(module, cfgClass, "isSupportVideoToMovieEffectButton",
                FeatureSwitches.KEY_CAM_PRO_VIDEO, "video");

        // 仅放行硬件实测支持 8K 的后置 Master（S5KHP9）
        count += hookMethod(module, cfgClass, "isSupport8KVideo",
                new Class<?>[] { String.class, boolean.class },
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_PRO_VIDEO)) {
                            String camType = (String) chain.getArg(0);
                            boolean isFront = ((Boolean) chain.getArg(1)).booleanValue();
                            if (!isFront && "Master".equals(camType)) {
                                return Boolean.TRUE;
                            }
                        }
                        return chain.proceed();
                    }
                });

        // ============================================================
        // 4. 风光专业 Pro / 星空人像 / 艺术月亮 / AI LivePhoto / 抓拍变焦
        // ============================================================
        // SceneryConfiguration V5 -> V4：解封风光专业模式 SceneryPro + SuperRAW + 长焦地平线矫正
        count += hookMethod(module, cfgClass, "sceneryConfiguration", new Class<?>[0],
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_PHOTO_AI)) {
                            try {
                                Class<?> scCls = Hooks.loadClassOrNull(
                                        "com.android.camera.featureconfig.configuration.scenery.SceneryConfiguration", cl);
                                Class<?> verCls = Hooks.loadClassOrNull(
                                        "com.android.camera.featureconfig.configuration.scenery.SceneryConfiguration$VERSION", cl);
                                if (scCls != null && verCls != null) {
                                    @SuppressWarnings("unchecked")
                                    Object v4 = Enum.valueOf((Class<Enum>) verCls, "V4");
                                    Method build = Hooks.findMethodOrNull(scCls, "build", verCls);
                                    if (build != null) {
                                        return build.invoke(null, v4);
                                    }
                                }
                            } catch (Throwable t) {
                                Logx.w("Camera: sceneryConfiguration V4 failed", t);
                            }
                        }
                        return chain.proceed();
                    }
                });

        count += hookBoolTrue(module, cfgClass, "isSupportArtMoon",
                FeatureSwitches.KEY_CAM_PHOTO_AI);
        count += hookBoolTrue(module, cfgClass, "isSupportStarrySkyPortrait",
                FeatureSwitches.KEY_CAM_PHOTO_AI);
        count += hookBoolTrue(module, cfgClass, "isSupportFireworksPortraitRecommend",
                FeatureSwitches.KEY_CAM_PHOTO_AI);
        count += hookBoolTrue(module, cfgClass, "isSupportBirdFlowerDetect",
                FeatureSwitches.KEY_CAM_PHOTO_AI);
        count += hookBoolTrue(module, cfgClass, "isSupportAiLivephoto",
                FeatureSwitches.KEY_CAM_PHOTO_AI);
        count += hookBoolTrue(module, cfgClass, "isLivePhotoVideoUseP3",
                FeatureSwitches.KEY_CAM_PHOTO_AI);
        count += hookBoolTrue(module, cfgClass, "isSupportFullModeFocalZoom",
                FeatureSwitches.KEY_CAM_PHOTO_AI);
        count += hookBoolTrue(module, cfgClass, "isSupportSelectZoomRatioAppearance",
                FeatureSwitches.KEY_CAM_PHOTO_AI);
        count += hookBoolTrue(module, cfgClass, "isSupportUsbHandle",
                FeatureSwitches.KEY_CAM_PHOTO_AI);
        count += hookBoolTrue(module, cfgClass, "isSupportZoomCircleFront",
                FeatureSwitches.KEY_CAM_PHOTO_AI);
        count += hookIntConst(module, cfgClass, "getLivePhotoCaptureCount", 5,
                FeatureSwitches.KEY_CAM_PHOTO_AI);
        count += hookIntConst(module, cfgClass, "getExternalTeleVersion", 2,
                FeatureSwitches.KEY_CAM_PHOTO_AI);
        count += hookIntConst(module, cfgClass, "getDistanceValueVersion", 1,
                FeatureSwitches.KEY_CAM_PHOTO_AI);

        count += hookStringPredicateTrue(module, cfgClass, "isSupportFrontNightSceneRecommend",
                FeatureSwitches.KEY_CAM_PHOTO_AI, "photo", "portrait");
        count += hookStringPredicateTrue(module, cfgClass, "isSupportZoomShortcutButton",
                FeatureSwitches.KEY_CAM_PHOTO_AI, "ai_create");
        count += hookStringPredicateTrue(module, cfgClass, "isSupportSatPip",
                FeatureSwitches.KEY_CAM_PHOTO_AI, "ai_create", "stage_video");
        count += hookStringPredicateTrue(module, cfgClass, "isModuleSupportSatPro",
                FeatureSwitches.KEY_CAM_PHOTO_AI, "photo", "stage_photo", "scenery", "ai_create");
        count += hookStringPredicateTrue(module, cfgClass, "isSupport200MP",
                FeatureSwitches.KEY_CAM_PHOTO_AI, "ai_agent");
        count += hookStringPredicateTrue(module, cfgClass, "isSupportMultiCameraThirdIntent",
                FeatureSwitches.KEY_CAM_PHOTO_AI, "photo", "video", "document");

        count += hookMethod(module, cfgClass, "isSupportPortraitHighResolution",
                new Class<?>[] { boolean.class },
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_PHOTO_AI)) {
                            return Boolean.TRUE;
                        }
                        return chain.proceed();
                    }
                });

        count += hookMethod(module, cfgClass, "isSupportLivePhotoXdr",
                new Class<?>[] { String.class, boolean.class },
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_PHOTO_AI)) {
                            String mod = (String) chain.getArg(0);
                            boolean isFront = ((Boolean) chain.getArg(1)).booleanValue();
                            if (!isFront && "photo".equals(mod)) {
                                return Boolean.TRUE;
                            }
                        }
                        return chain.proceed();
                    }
                });

        count += hookMethod(module, cfgClass, "isSupportLiveSpecs",
                new Class<?>[] { String.class, boolean.class },
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_PHOTO_AI)
                                && "photo".equals(chain.getArg(0))) {
                            return Arrays.asList("1", "2");
                        }
                        return chain.proceed();
                    }
                });

        count += hookMethod(module, cfgClass, "isSupportCloudyMagic",
                new Class<?>[] { String.class, boolean.class },
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_PHOTO_AI)) {
                            String mod = (String) chain.getArg(0);
                            boolean isFront = ((Boolean) chain.getArg(1)).booleanValue();
                            if (!isFront && "photo".equals(mod)) {
                                return Boolean.TRUE;
                            }
                        }
                        return chain.proceed();
                    }
                });

        count += hookMethod(module, cfgClass, "isSupportManualFocus",
                new Class<?>[] { boolean.class, String.class },
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_PHOTO_AI)) {
                            boolean isFront = ((Boolean) chain.getArg(0)).booleanValue();
                            String mod = (String) chain.getArg(1);
                            if (!isFront && "ai_agent".equals(mod)) {
                                return Boolean.TRUE;
                            }
                        }
                        return chain.proceed();
                    }
                });

        count += hookMethod(module, cfgClass, "isSupportAIVision", new Class<?>[0],
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object orig = chain.proceed();
                        if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_PHOTO_AI)
                                && orig instanceof Integer && ((Integer) orig).intValue() > 0) {
                            return Integer.valueOf(Math.max(((Integer) orig).intValue(), 10));
                        }
                        return orig;
                    }
                });

        count += hookMethod(module, cfgClass, "getTDRSupportModule", new Class<?>[0],
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object orig = chain.proceed();
                        if (!FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_PHOTO_AI)
                                || !(orig instanceof String[])) {
                            return orig;
                        }
                        LinkedHashSet<String> set = new LinkedHashSet<String>(Arrays.asList((String[]) orig));
                        set.add("stage_photo");
                        return set.toArray(new String[0]);
                    }
                });

        count += hookMethod(module, cfgClass, "getMotionDeblurModuleVersion",
                new Class<?>[] { boolean.class },
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_CAM_PHOTO_AI)
                                && !((Boolean) chain.getArg(0)).booleanValue()) {
                            return Integer.valueOf(9);
                        }
                        return chain.proceed();
                    }
                });

        // ============================================================
        // 5. 独立可切扩展项：空间照片/空间视频 V2 + 25MP 融合模式
        // ============================================================
        count += hookIntConst(module, cfgClass, "getSpatialCameraVersion", 2,
                FeatureSwitches.KEY_CAM_EXPERIMENTAL);
        count += hookStringPredicateTrue(module, cfgClass, "isSupport25MP",
                FeatureSwitches.KEY_CAM_EXPERIMENTAL, "photo", "scenery");

        Logx.i("Camera: installed " + count + " hooks on " + cfgClass.getSimpleName());
        return count;
    }

    private static Class<?> resolveFeatureConfigClass(ClassLoader cl) {
        String model = Hooks.getSystemProperty("ro.product.model.bbk", "");
        if (model != null && !model.isEmpty()) {
            Class<?> direct = Hooks.findClassOrNull(
                    "com.android.camera.featureconfig.FeatureConfig_" + model, cl);
            if (direct != null) {
                return direct;
            }
            Class<?> meat = Hooks.findClassOrNull(
                    "com.android.camera.featureconfig.FeatureConfig_meat_" + model, cl);
            if (meat != null) {
                return meat;
            }
        }
        Class<?> pd2545 = Hooks.findClassOrNull(
                "com.android.camera.featureconfig.FeatureConfig_meat_PD2545", cl);
        if (pd2545 != null) {
            return pd2545;
        }
        return Hooks.findClassOrNull(
                "com.android.camera.featureconfig.configuration.loader.FeatureConfig_MEAT", cl);
    }

    private static int hookMethod(
            XposedModule module,
            Class<?> cls,
            String name,
            Class<?>[] paramTypes,
            XposedInterface.Hooker hooker) {
        Method m = Hooks.findMethodOrNull(cls, name, paramTypes);
        if (m == null) {
            Logx.d("Camera: method not found " + cls.getSimpleName() + "#" + name);
            return 0;
        }
        try {
            Hooks.hook(module, m, hooker);
            return 1;
        } catch (Throwable t) {
            Logx.w("Camera: hook failed " + m.getDeclaringClass().getSimpleName() + "#" + name, t);
            return 0;
        }
    }

    private static int hookBoolTrue(
            XposedModule module, Class<?> cls, String name, final String switchKey) {
        return hookMethod(module, cls, name, new Class<?>[0], new XposedInterface.Hooker() {
            @Override
            public Object intercept(XposedInterface.Chain chain) throws Throwable {
                if (FeatureSwitches.isEnabled(switchKey)) {
                    return Boolean.TRUE;
                }
                return chain.proceed();
            }
        });
    }

    private static int hookIntConst(
            XposedModule module, Class<?> cls, String name, final int value, final String switchKey) {
        return hookMethod(module, cls, name, new Class<?>[0], new XposedInterface.Hooker() {
            @Override
            public Object intercept(XposedInterface.Chain chain) throws Throwable {
                if (FeatureSwitches.isEnabled(switchKey)) {
                    return Integer.valueOf(value);
                }
                return chain.proceed();
            }
        });
    }

    private static int hookStringPredicateTrue(
            XposedModule module, Class<?> cls, String name, final String switchKey, String... targets) {
        final Set<String> targetSet = new LinkedHashSet<String>(Arrays.asList(targets));
        return hookMethod(module, cls, name, new Class<?>[] { String.class },
                new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        if (FeatureSwitches.isEnabled(switchKey)) {
                            Object arg0 = chain.getArg(0);
                            if (arg0 instanceof String && targetSet.contains((String) arg0)) {
                                return Boolean.TRUE;
                            }
                        }
                        return chain.proceed();
                    }
                });
    }

    private static int hookEnumReturn(
            XposedModule module,
            Class<?> cls,
            String methodName,
            final String enumClassName,
            final String enumConstName,
            final ClassLoader cl,
            final String switchKey) {
        return hookMethod(module, cls, methodName, new Class<?>[0], new XposedInterface.Hooker() {
            @Override
            public Object intercept(XposedInterface.Chain chain) throws Throwable {
                if (FeatureSwitches.isEnabled(switchKey)) {
                    try {
                        Class<?> enumCls = Hooks.loadClassOrNull(enumClassName, cl);
                        if (enumCls != null && enumCls.isEnum()) {
                            @SuppressWarnings("unchecked")
                            Object val = Enum.valueOf((Class<Enum>) enumCls, enumConstName);
                            return val;
                        }
                    } catch (Throwable t) {
                        Logx.w("Camera: enum " + enumClassName + "." + enumConstName + " failed", t);
                    }
                }
                return chain.proceed();
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static ArrayList<String> copyStringListField(Class<?> cls, String fieldName) {
        Object v = Hooks.getStaticFieldOrNull(cls, fieldName);
        if (v instanceof List) {
            return new ArrayList<String>((List<String>) v);
        }
        return null;
    }
}
