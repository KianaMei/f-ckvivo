package dev.xhook.timeline;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import dev.xhook.Config;
import dev.xhook.Runtime;

/**
 * 源头 FeatureSwitch 净化（零混淆类名依赖）。
 *
 * <p>Hook {@code com.x.featureswitches.FeatureSwitchesRepositoryImpl} 的
 * {@code getBoolean} / {@code peekBoolean} 与 {@code getInt} / {@code peekInt} /
 * {@code getLong} / {@code peekLong}，按模块设置动态控制八类开关：</p>
 * <ul>
 *   <li>Google SSP 程序化广告开关（随 {@link Config#KEY_AD_FILTER}）；</li>
 *   <li>Premium 升级/付费墙/认证推销开关（随 {@link Config#KEY_HIDE_UPSELLS}）；</li>
 *   <li>帖子内 Grok 提示/分析/Imagine 开关（随 {@link Config#KEY_HIDE_GROK_PROMPTS}）
 *       —— <b>刻意不触碰 {@code android_webview_grok_tab_enabled}</b>，
 *       避免破坏底栏 5 槽导航栏槽位契约；</li>
 *   <li>12.45+ 首页顶栏双击刷新开关（随 {@link Config#KEY_BLOCK_HOME_RESELECT}）；</li>
 *   <li>回前台自动刷新超时阈值 {@code timeline_auto_refresh_on_foreground_timeout_millis}
 *       （随 {@link Config#KEY_BLOCK_REFRESH}，源头拉长至约 12.4 天，与 {@link RefreshGuard} 协同）；</li>
 *   <li>折叠屏内屏大屏新版紧凑侧边栏 {@code android_large_screens_sidebars_enabled}
 *       （随 {@link Config#KEY_LARGE_SCREEN_SIDEBARS}，默认开启，锁定 72dp 窄栏与全量快捷入口）；</li>
 *   <li>折叠屏内屏私信左右双栏 {@code android_large_screens_dm_split_enabled}
 *       （随 {@link Config#KEY_LARGE_SCREEN_DM_SPLIT}，默认开启）；</li>
 *   <li>外屏/小屏原厂液态玻璃底栏 {@code android_x_lite_glass_bottom_nav_enabled}
 *       （随 {@link Config#KEY_GLASS_BOTTOM_NAV}，默认开启；与 LiquidTab 底栏互斥）。</li>
 * </ul>
 */
public final class FeatureSwitchHook {
    private static final String REPO_CLASS =
            "com.x.featureswitches.FeatureSwitchesRepositoryImpl";

    private static final String TITLE_TAP_REFRESH_SWITCH =
            "home_timeline_navigation_tap_to_refresh_at_top_enabled";

    public static final String FOREGROUND_REFRESH_TIMEOUT_SWITCH =
            "timeline_auto_refresh_on_foreground_timeout_millis";

    public static final String LARGE_SCREEN_SIDEBARS_SWITCH =
            "android_large_screens_sidebars_enabled";

    public static final String LARGE_SCREEN_DM_SPLIT_SWITCH =
            "android_large_screens_dm_split_enabled";

    public static final String LARGE_SCREEN_HORIZONTAL_INSET_SWITCH =
            "android_large_screens_horizontal_inset_enabled";

    public static final String GLASS_BOTTOM_NAV_SWITCH =
            "android_x_lite_glass_bottom_nav_enabled";

    /** 约 12.4 天（Integer.MAX_VALUE / 2），避免在毫秒时间戳加法中触发 int 溢出。 */
    public static final int FOREGROUND_REFRESH_TIMEOUT_MS = Integer.MAX_VALUE / 2;

    private static final Set<String> SSP_AD_SWITCHES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "android_x_lite_ssp_ads_enabled",
                    "ssp_ads_home_enabled",
                    "ssp_ads_tweet_details",
                    "ssp_ads_immersive",
                    "ssp_ads_profile",
                    "ssp_ads_spotlight",
                    "ssp_ads_home_client_only_integration",
                    "ssp_ads_immersive_client_only_integration",
                    "ssp_ads_profile_client_only_integration_enabled",
                    "ssp_ads_tweet_details_client_only_integration"
            )));

    private static final Set<String> UPSELL_SWITCHES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "subscriptions_upsells_premium_home_nav_enabled",
                    "subscriptions_upsells_premium_home_nav_offer_enabled",
                    "subscriptions_upsells_home_nav_follow_button_enabled",
                    "premium_paywall_on_app_load_journey_enabled",
                    "subscriptions_upsells_drawer_discount_enabled",
                    "subscriptions_upsells_get_verified_drawer_card_enabled",
                    "subscriptions_upsells_get_verified_drawer_card_discount_enabled",
                    "subscriptions_upsells_get_verified_drawer_pill_enabled",
                    "subscriptions_upsells_get_verified_profile",
                    "subscriptions_upsells_get_verified_profile_card",
                    "subscriptions_upsells_get_verified_profile_discount_own_enabled",
                    "subscriptions_upsells_get_verified_profile_discount_visitor_enabled",
                    "subscriptions_upsells_verified_profile_visitor_upsell_enabled",
                    "subscriptions_upsells_verified_profile_visitor_upsell_redesign_enabled",
                    "subscriptions_upsell_visitor_verified_profile",
                    "subscriptions_upsells_analytics_profile_enabled",
                    "subscriptions_upsells_bookmark_folders_enabled",
                    "subscriptions_upsells_long_video_upload_composer_enabled",
                    "subscriptions_upsells_articles_post_composer_promo_variant_enabled",
                    "android_composer_boost_upsell_enabled",
                    "x_lite_dismiss_ad_premium_upsell_enabled",
                    "x_lite_quick_promote_enabled",
                    "x_lite_quick_promote_nux_enabled"
            )));

    /** 仅清理帖子/媒体内 Grok 提示与按钮，不隐藏底栏 Grok Tab 以保证与 LiquidTab 5 槽兼容。 */
    private static final Set<String> GROK_PROMPT_SWITCHES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "is_grok_analysis_button_enabled",
                    "grok_android_analyze_timelines_enabled",
                    "grok_android_analyze_long_press_menu_enabled",
                    "grok_android_imagine_cta_enabled",
                    "grok_android_imagine_cta_profile_enabled",
                    "grok_android_download_grok_cta_enabled",
                    "grok_android_imagine_create_your_own_enabled",
                    "grok_android_grok_bot_post_cta_enabled",
                    "grok_android_grok_bot_reply_cta_enabled",
                    "grok_edit_with_grok_button_under_post_focal_enabled",
                    "grok_edit_with_grok_button_under_post_preview_enabled",
                    "grok_android_tab_badge_enabled"
            )));

    private static final Set<String> LOGGED = ConcurrentHashMap.newKeySet();
    private static volatile boolean installed;

    private FeatureSwitchHook() {
    }

    public static void install(ClassLoader classLoader) {
        if (installed) {
            return;
        }
        installed = true;
        int boolHooked = 0;
        int timeoutHooked = 0;
        try {
            Class<?> repo = Class.forName(REPO_CLASS, false, classLoader);
            for (Method method : repo.getDeclaredMethods()) {
                String name = method.getName();
                Class<?>[] params = method.getParameterTypes();
                if (params.length < 1 || params[0] != String.class) {
                    continue;
                }
                Class<?> ret = method.getReturnType();
                if (("getBoolean".equals(name) || "peekBoolean".equals(name))
                        && ret == boolean.class) {
                    method.setAccessible(true);
                    if (Runtime.hook(method, chain -> {
                        try {
                            Object arg0 = chain.getArg(0);
                            if (arg0 instanceof String) {
                                String key = (String) arg0;
                                if (shouldForceFalse(key)) {
                                    if (LOGGED.add(key + "#false")) {
                                        Runtime.log("FeatureSwitch forced false: " + key);
                                    }
                                    return Boolean.FALSE;
                                }
                                if (shouldForceTrue(key)) {
                                    if (LOGGED.add(key + "#true")) {
                                        Runtime.log("FeatureSwitch forced true: " + key);
                                    }
                                    return Boolean.TRUE;
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                        return chain.proceed();
                    }) != null) {
                        boolHooked++;
                    }
                } else if (("getInt".equals(name) || "peekInt".equals(name))
                        && (ret == int.class || ret == Integer.class)) {
                    method.setAccessible(true);
                    if (Runtime.hook(method, chain -> {
                        try {
                            Object arg0 = chain.getArg(0);
                            if (arg0 instanceof String && shouldExtendRefreshTimeout((String) arg0)) {
                                if (LOGGED.add(arg0 + "#int")) {
                                    Runtime.log("FeatureSwitch extended refresh timeout(int): "
                                            + arg0 + " -> " + FOREGROUND_REFRESH_TIMEOUT_MS);
                                }
                                return Integer.valueOf(FOREGROUND_REFRESH_TIMEOUT_MS);
                            }
                        } catch (Throwable ignored) {
                        }
                        return chain.proceed();
                    }) != null) {
                        timeoutHooked++;
                    }
                } else if (("getLong".equals(name) || "peekLong".equals(name))
                        && (ret == long.class || ret == Long.class)) {
                    method.setAccessible(true);
                    if (Runtime.hook(method, chain -> {
                        try {
                            Object arg0 = chain.getArg(0);
                            if (arg0 instanceof String && shouldExtendRefreshTimeout((String) arg0)) {
                                if (LOGGED.add(arg0 + "#long")) {
                                    Runtime.log("FeatureSwitch extended refresh timeout(long): "
                                            + arg0 + " -> " + FOREGROUND_REFRESH_TIMEOUT_MS);
                                }
                                return Long.valueOf(FOREGROUND_REFRESH_TIMEOUT_MS);
                            }
                        } catch (Throwable ignored) {
                        }
                        return chain.proceed();
                    }) != null) {
                        timeoutHooked++;
                    }
                }
            }
            Runtime.log("FeatureSwitchHook installed, bool=" + boolHooked
                    + " timeout=" + timeoutHooked);
        } catch (Throwable throwable) {
            Runtime.error("FeatureSwitchHook unavailable", throwable);
        }
    }

    public static boolean shouldExtendRefreshTimeout(String key) {
        return FOREGROUND_REFRESH_TIMEOUT_SWITCH.equals(key)
                && Runtime.bool(Config.KEY_BLOCK_REFRESH, false);
    }

    public static boolean shouldForceFalse(String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        if (SSP_AD_SWITCHES.contains(key)) {
            return Runtime.bool(Config.KEY_AD_FILTER, true);
        }
        if (UPSELL_SWITCHES.contains(key)) {
            return Runtime.bool(Config.KEY_HIDE_UPSELLS, true);
        }
        if (GROK_PROMPT_SWITCHES.contains(key)) {
            return Runtime.bool(Config.KEY_HIDE_GROK_PROMPTS, false);
        }
        if (TITLE_TAP_REFRESH_SWITCH.equals(key)) {
            return Runtime.bool(Config.KEY_BLOCK_HOME_RESELECT, true);
        }
        return false;
    }

    public static boolean shouldForceTrue(String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        if (LARGE_SCREEN_SIDEBARS_SWITCH.equals(key)) {
            return Runtime.bool(Config.KEY_LARGE_SCREEN_SIDEBARS, true);
        }
        if (LARGE_SCREEN_DM_SPLIT_SWITCH.equals(key)) {
            return Runtime.bool(Config.KEY_LARGE_SCREEN_DM_SPLIT, true);
        }
        if (LARGE_SCREEN_HORIZONTAL_INSET_SWITCH.equals(key)) {
            return Runtime.bool(Config.KEY_LARGE_SCREEN_SIDEBARS, true)
                    || Runtime.bool(Config.KEY_LARGE_SCREEN_DM_SPLIT, true);
        }
        if (GLASS_BOTTOM_NAV_SWITCH.equals(key)) {
            return Runtime.bool(Config.KEY_GLASS_BOTTOM_NAV, true);
        }
        return false;
    }
}
