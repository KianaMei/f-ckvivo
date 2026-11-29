package dev.ganvivo.imagingunlocker;

import android.content.Context;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * vivo 原厂相册（com.vivo.gallery）软件门禁全解封。
 *
 * 两大解封层（均基于 X Fold6 实机 VivoGallery.apk 反编译核实）：
 *  1. CommonSwitchDataManager：对 28 个已逐条核实为正向能力的软件开关直接返回 true；
 *     严格排除付费墙（100054）、强制 AI 水印（100057）、减弱动效（100026）、跳过算法（100021）、
 *     温升限频（100014）、低端隐藏 4K 提示（100070）等负向开关，以及当前固件不可用/已下线项：
 *     500021（AI Agent 2.0：仅放行 X500 系列 PD2602/PD2608/PD2609，本机缺云端白名单、
 *     /vendor/camera3rd/nti/model.json 及 Vivo3rdAlgoService agent-engine/agent-seedlpr 后端）、
 *     100060（五官认证照：ov.i.a() 查完开关直接 return false，官方已下线）。
 *  2. OriginOS 7.0 水印引擎（WatermarkTemplatesUtils7 / p0）与旧版 WatermarkTemplatesUtils：
 *     解除机型白名单与过期时间限制，并从 APK 内置的 S/iQOO/V 系列配置中合入已核实带本地资产的联名模板
 *     （蔡司蓝标内嵌、迪士尼 2026 五款、迪士尼 2025、罗小黑、周杰伦《晴天》、CMF、iQOO 参数等）。
 */
final class GalleryUnlockerHooks {

    /**
     * 已逐条核实为纯正向软件门禁的 28 个 switchCode（绝不含任何负向/付费/降级开关）。
     */
    private static final Set<String> POSITIVE_SWITCH_CODES = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    // 影调、联名与水印
                    "500017", // 全量 BIT 影调（大师日光/大师夜景/理光正负片/富士 CC&NC/人文银盐）
                    "500022", // 周杰伦《晴天》风格影调
                    "500023", // 拼图-周杰伦《晴天》联名音乐
                    "500001", // 蔡司水印
                    "100052", // 机型定制水印
                    "100028", // iQOO 定制边框
                    // 专业视频与动态照片
                    "100063", // LOG 还原监看方式
                    "100033", // 杜比视界编辑与渲染（X Fold6 原生运行 dolbycodec2）
                    "100051", // 原画质
                    "100044", // 舞台原声降噪
                    "500013", // LivePhoto 音频降噪
                    "100023", // LivePhoto 编辑
                    "100029", // 动态照片自动播放开关
                    "100032", // 运动多风格动图播放 2 秒
                    // AI 修图与画质增强（排除 500021 AI Agent 2.0 与 100060 五官认证照）
                    "100058", // AI 构图
                    "100068", // AI 风格
                    "100055", // 定制美颜
                    "100003", // 一键换妆
                    "100009", // 去摩尔纹
                    "500005", // 炫光减弱
                    "500018", // 证照隐私保护
                    // 空间视效、动态贴纸与交互
                    "100067", // 空间视效 3D
                    "100069", // 空间视效 4D
                    "100066", // 动态贴纸
                    "100071", // 贴纸描边编辑
                    "100072", // Live 涂鸦文字及新增素材
                    "100064", // 相册支持手柄外设
                    "100027"  // 即刻文本开放分屏小窗
            )));

    /**
     * 已确认 VivoGallery.apk/assets/template/ 内自带本地资产的跨系列隐藏水印模板。
     */
    private static final String[] EXTRA_SERIES_WM_CONFIGS = new String[] {
            "watermark/s_watermark_build_in_config_7_0.json",
            "watermark/iqoo_watermark_build_in_config_7_0.json",
            "watermark/v_watermark_build_in_config_7_0_overseas.json"
    };

    private static final Set<String> VERIFIED_CROSS_SERIES_TEMPLATES = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList(
                    "BORDER_PHOTO_LUOXIAOHEI", // assets/template/LuoXiaoHei-20260923
                    "BORDER_PHOTO_SKY",        // assets/template/BorderPhotoSkyS60-20260923
                    "BORDER_PHOTO_CMF",        // assets/template/BorderPhotoCMFS60-20260923
                    "PARAMETERS_IQOO",         // assets/template/ParametersIqooImage-20260828
                    "MALAYSIA_2026",           // assets/template/Malaysia2026-20260923
                    "WONDERFUL_INDONESIA"      // assets/template/WonderfulIndonesia-20260923
            )));

    private GalleryUnlockerHooks() {
    }

    static int install(XposedModule module, ClassLoader cl) {
        int count = 0;
        count += installCommonSwitchHooks(module, cl);
        count += installWatermark7Hooks(module, cl);
        count += installLegacyWatermarkHooks(module, cl);
        Logx.i("Gallery: installed " + count + " hooks total");
        return count;
    }

    /**
     * Hook CommonSwitchDataManager：同时按签名匹配 (Context, String) 与 (Context, String, String, String)，
     * 兼容 R8 混淆方法名（实机为 i / j / k）及未来版本可能改名。
     */
    private static int installCommonSwitchHooks(XposedModule module, ClassLoader cl) {
        Class<?> mgrCls = Hooks.findClassOrNull(
                "com.vivo.commonlibrary.configs.CommonSwitchDataManager", cl);
        if (mgrCls == null) {
            Logx.w("Gallery: CommonSwitchDataManager not found");
            return 0;
        }
        int hooked = 0;
        for (Method m : mgrCls.getDeclaredMethods()) {
            if (m.getReturnType() != boolean.class) {
                continue;
            }
            Class<?>[] pt = m.getParameterTypes();
            boolean is2Arg = pt.length == 2
                    && pt[0] == Context.class && pt[1] == String.class;
            boolean is4Arg = pt.length == 4
                    && pt[0] == Context.class && pt[1] == String.class
                    && pt[2] == String.class && pt[3] == String.class;
            if (!is2Arg && !is4Arg) {
                continue;
            }
            try {
                m.setAccessible(true);
                Hooks.hook(module, m, new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_GAL_SWITCHES)) {
                            Object codeObj = chain.getArg(1);
                            if (codeObj instanceof String
                                    && POSITIVE_SWITCH_CODES.contains((String) codeObj)) {
                                return Boolean.TRUE;
                            }
                        }
                        return chain.proceed();
                    }
                });
                hooked++;
            } catch (Throwable t) {
                Logx.w("Gallery: hook CommonSwitchDataManager#" + m.getName() + " failed", t);
            }
        }
        Logx.i("Gallery: CommonSwitchDataManager hooked=" + hooked);
        return hooked;
    }

    /**
     * Hook OriginOS 7.0 水印引擎（com.vivo.photoeditormodule.watermark.util.p0 / TAG=WatermarkTemplatesUtils7）。
     */
    private static int installWatermark7Hooks(XposedModule module, final ClassLoader cl) {
        Class<?> wm7Cls = Hooks.findClassOrNull(
                "com.vivo.photoeditormodule.watermark.util.p0", cl);
        Class<?> tplCls = Hooks.findClassOrNull(
                "com.vivo.photoeditormodule.watermark.data.json.WaterMarkTemplate", cl);
        if (wm7Cls == null || tplCls == null) {
            Logx.w("Gallery: WatermarkTemplatesUtils7(p0) or WaterMarkTemplate not found");
            return 0;
        }
        int hooked = 0;

        // 1. 放行机型校验 A(WaterMarkTemplate)、时间校验 E(WaterMarkTemplate) 及项目+LIVE_4K校验 z(Context, WaterMarkTemplate)
        Method mProject = Hooks.findMethodOrNull(wm7Cls, "A", tplCls);
        Method mTime = Hooks.findMethodOrNull(wm7Cls, "E", tplCls);
        Method mValidProj = Hooks.findMethodOrNull(wm7Cls, "z", Context.class, tplCls);

        XposedInterface.Hooker allowTrue = new XposedInterface.Hooker() {
            @Override
            public Object intercept(XposedInterface.Chain chain) throws Throwable {
                if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_GAL_WATERMARKS)) {
                    return Boolean.TRUE;
                }
                return chain.proceed();
            }
        };
        if (mProject != null) {
            Hooks.hook(module, mProject, allowTrue);
            hooked++;
        }
        if (mTime != null) {
            Hooks.hook(module, mTime, allowTrue);
            hooked++;
        }
        if (mValidProj != null) {
            Hooks.hook(module, mValidProj, allowTrue);
            hooked++;
        }

        // 2. After-Hook G(Context)：合入 S / iQOO / V 序列中 APK 内实存资产的联名模板
        final Method mLoadAssets = Hooks.findMethodOrNull(wm7Cls, "G", Context.class);
        final Method mReadAsset = Hooks.findMethodOrNull(wm7Cls, "t", Context.class, String.class);
        final Method mAddToGroup = Hooks.findMethodOrNull(
                wm7Cls, "n", LinkedHashMap.class, String.class, tplCls);
        if (mLoadAssets != null && mReadAsset != null && mAddToGroup != null) {
            Hooks.hook(module, mLoadAssets, new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    Object res = chain.proceed();
                    if (!FeatureSwitches.isEnabled(FeatureSwitches.KEY_GAL_WATERMARKS)) {
                        return res;
                    }
                    if (!(res instanceof LinkedHashMap)) {
                        return res;
                    }
                    Context ctx = (Context) chain.getArg(0);
                    Object self = chain.getThisObject();
                    if (ctx == null || self == null) {
                        return res;
                    }
                    try {
                        mergeCrossSeriesTemplates(cl, self, ctx, (LinkedHashMap<?, ?>) res,
                                mReadAsset, mAddToGroup);
                    } catch (Throwable t) {
                        Logx.w("Gallery: mergeCrossSeriesTemplates failed", t);
                    }
                    return res;
                }
            });
            hooked++;
        }

        Logx.i("Gallery: WatermarkTemplatesUtils7 hooked=" + hooked);
        return hooked;
    }

    @SuppressWarnings("unchecked")
    private static void mergeCrossSeriesTemplates(
            ClassLoader cl,
            Object wm7Instance,
            Context ctx,
            LinkedHashMap<?, ?> map,
            Method mReadAsset,
            Method mAddToGroup) throws Throwable {
        Class<?> cfgCls = Hooks.loadClassOrNull(
                "com.vivo.photoeditormodule.watermark.data.json.NewJsonWMConfigData", cl);
        Class<?> gsonCls = Hooks.loadClassOrNull("com.google.gson.Gson", cl);
        Class<?> tplCls = Hooks.loadClassOrNull(
                "com.vivo.photoeditormodule.watermark.data.json.WaterMarkTemplate", cl);
        if (cfgCls == null || gsonCls == null || tplCls == null) {
            return;
        }
        Method mFromJson = Hooks.findMethodOrNull(gsonCls, "fromJson", String.class, Class.class);
        Method mGetList = Hooks.findMethodOrNull(cfgCls, "getWatermarkList");
        Method mGetId = Hooks.findMethodOrNull(tplCls, "getTemplateId");
        Method mGetGroup = Hooks.findMethodOrNull(tplCls, "getGroupName");
        Method mGetVer = Hooks.findMethodOrNull(tplCls, "getVersion");
        Method mSetDlVer = Hooks.findMethodOrNull(tplCls, "setDownloadedVersion", int.class);
        if (mFromJson == null || mGetList == null || mGetId == null || mGetGroup == null) {
            return;
        }

        Set<String> existing = new HashSet<String>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            Object val = entry.getValue();
            if (val instanceof List) {
                for (Object tpl : (List<?>) val) {
                    Object tid = mGetId.invoke(tpl);
                    if (tid instanceof String) {
                        existing.add((String) tid);
                    }
                }
            }
        }

        Object gson = gsonCls.getDeclaredConstructor().newInstance();
        int added = 0;
        for (String assetPath : EXTRA_SERIES_WM_CONFIGS) {
            Object jsonObj = mReadAsset.invoke(wm7Instance, ctx, assetPath);
            if (!(jsonObj instanceof String) || ((String) jsonObj).isEmpty()) {
                continue;
            }
            Object parsed = mFromJson.invoke(gson, jsonObj, cfgCls);
            if (parsed == null) {
                continue;
            }
            Object listObj = mGetList.invoke(parsed);
            if (!(listObj instanceof List)) {
                continue;
            }
            for (Object tpl : (List<?>) listObj) {
                if (tpl == null) {
                    continue;
                }
                Object tidObj = mGetId.invoke(tpl);
                if (!(tidObj instanceof String)) {
                    continue;
                }
                String tid = (String) tidObj;
                if (!VERIFIED_CROSS_SERIES_TEMPLATES.contains(tid) || existing.contains(tid)) {
                    continue;
                }
                Object grpObj = mGetGroup.invoke(tpl);
                String grp = grpObj instanceof String ? (String) grpObj : "cooperation";
                if (mGetVer != null && mSetDlVer != null) {
                    Object verObj = mGetVer.invoke(tpl);
                    int ver = (verObj instanceof Integer) ? ((Integer) verObj).intValue() : 1;
                    mSetDlVer.invoke(tpl, Integer.valueOf(ver));
                }
                mAddToGroup.invoke(wm7Instance, map, grp, tpl);
                existing.add(tid);
                added++;
            }
        }
        if (added > 0) {
            Logx.i("Gallery: merged " + added + " cross-series watermark templates");
        }
    }

    /**
     * 兜底 Hook 旧版 WatermarkTemplatesUtils（部分编辑页与历史相框沿用）。
     */
    private static int installLegacyWatermarkHooks(XposedModule module, ClassLoader cl) {
        Class<?> legacyCls = Hooks.findClassOrNull(
                "com.vivo.photoeditormodule.watermark.util.WatermarkTemplatesUtils", cl);
        Class<?> cfgCls = Hooks.findClassOrNull(
                "com.vivo.photoeditormodule.watermark.data.json.JsonWMTemplateConfig", cl);
        Class<?> exifCls = Hooks.findClassOrNull(
                "com.vivo.photoeditormodule.frame.Exifbean", cl);
        if (legacyCls == null || cfgCls == null) {
            return 0;
        }
        XposedInterface.Hooker allowTrue = new XposedInterface.Hooker() {
            @Override
            public Object intercept(XposedInterface.Chain chain) throws Throwable {
                if (FeatureSwitches.isEnabled(FeatureSwitches.KEY_GAL_WATERMARKS)) {
                    return Boolean.TRUE;
                }
                return chain.proceed();
            }
        };
        int hooked = 0;
        Method ms = Hooks.findMethodOrNull(legacyCls, "s", cfgCls);
        if (ms != null) {
            Hooks.hook(module, ms, allowTrue);
            hooked++;
        }
        Method mv = Hooks.findMethodOrNull(legacyCls, "v", cfgCls);
        if (mv != null) {
            Hooks.hook(module, mv, allowTrue);
            hooked++;
        }
        if (exifCls != null) {
            Method mu = Hooks.findMethodOrNull(legacyCls, "u", Context.class, cfgCls, exifCls);
            if (mu != null) {
                Hooks.hook(module, mu, allowTrue);
                hooked++;
            }
            Method mn = Hooks.findMethodOrNull(legacyCls, "n", cfgCls, exifCls);
            if (mn != null) {
                Hooks.hook(module, mn, allowTrue);
                hooked++;
            }
        }
        Logx.i("Gallery: Legacy WatermarkTemplatesUtils hooked=" + hooked);
        return hooked;
    }
}
