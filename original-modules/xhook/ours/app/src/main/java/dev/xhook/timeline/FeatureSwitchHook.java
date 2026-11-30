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

    public static final String PERSISTENT_BOTTOM_NAV_SWITCH =
            "android_x_lite_persistent_bottom_nav_enabled";

    public static final String PERSISTENT_BOTTOM_NAV_DM_SWITCH =
            "android_x_lite_persistent_bottom_nav_dm_enabled";

    public static final String SETTINGS_REDESIGN_SWITCH =
            "android_settings_redesign_enabled";

    public static final String HOME_BACK_FOR_YOU_SWITCH =
            "android_home_back_open_for_you_on_app_restart_enabled";

    public static final String HIDDEN_TABS_RELEASE_SWITCH =
            "x_android_navigation_hidden_tabs_release_on_hide_enabled";

    /**
     * X 12.46+ 原厂默认开启的「历史（书签+喜欢合并）」开关；开启时会把侧边栏与抽屉里的
     * 「书签」入口劫持成名为「历史」的书签+喜欢合并页。强制关闭以保持原生「书签」纯净独立，
     * 绝不与本模块的独立「浏览历史」入口混淆。
     */
    public static final String NATIVE_HISTORY_TAB_SWITCH =
            "android_history_enabled";

    /** 在 X 设置 → 时间线中暴露原生「打开帖子链接」选项（融合 Re:X 1.9.2，已在 X 12.46.1 DEX 核实）。 */
    public static final String OPEN_POST_LINKS_SETTING_SWITCH =
            "android_home_timeline_status_injections_opt_out_setting_enabled";

    /** 图片/视频/帖子/FAB 共享元素无缝缩放过渡开关（融合 Re:X 1.9.2，5 键全部已在 X 12.46.1 DEX 核实）。 */
    private static final Set<String> SHARED_ELEMENT_TRANSITION_SWITCHES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "android_xlite_shared_element_transitions_enabled",
                    "android_xlite_shared_element_video_transitions_enabled",
                    "android_xlite_shared_element_post_zoom_transitions_enabled",
                    "android_xlite_shared_element_post_zoom_in_flight_enabled",
                    "android_xlite_composer_fab_zoom_transition_enabled"
            )));

    /** 新版首页 X Logo 下拉刷新指示器开关（融合 Re:X 1.9.2，已在 X 12.46.1 DEX 核实）。 */
    private static final Set<String> LOGO_PULL_TO_REFRESH_SWITCHES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "android_home_timeline_logo_pull_to_refresh_enabled",
                    "android_home_timeline_logo_pull_to_refresh_finish_loop_pass_enabled"
            )));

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
                                    return Boolean.FALSE;
                                }
                                if (shouldForceTrue(key)) {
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
        if (HOME_BACK_FOR_YOU_SWITCH.equals(key)
                || HIDDEN_TABS_RELEASE_SWITCH.equals(key)) {
            return Runtime.bool(Config.KEY_PREVENT_JUMP_HOME, true);
        }
        if (NATIVE_HISTORY_TAB_SWITCH.equals(key)) {
            return Runtime.bool(Config.KEY_BROWSING_HISTORY, true);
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
                    || Runtime.bool(Config.KEY_LARGE_SCREEN_DM_SPLIT, true)
                    || Runtime.bool(Config.KEY_PERSISTENT_NAV, true);
        }
        if (GLASS_BOTTOM_NAV_SWITCH.equals(key)) {
            return Runtime.bool(Config.KEY_GLASS_BOTTOM_NAV, true);
        }
        if (PERSISTENT_BOTTOM_NAV_SWITCH.equals(key)
                || PERSISTENT_BOTTOM_NAV_DM_SWITCH.equals(key)
                || SETTINGS_REDESIGN_SWITCH.equals(key)) {
            return Runtime.bool(Config.KEY_PERSISTENT_NAV, true);
        }
        if (SHARED_ELEMENT_TRANSITION_SWITCHES.contains(key)) {
            return Runtime.bool(Config.KEY_SHARED_ELEMENT_TRANSITIONS, true);
        }
        if (LOGO_PULL_TO_REFRESH_SWITCHES.contains(key)) {
            return Runtime.bool(Config.KEY_LOGO_PULL_TO_REFRESH, true);
        }
        if (OPEN_POST_LINKS_SETTING_SWITCH.equals(key)) {
            return Runtime.bool(Config.KEY_OPEN_POST_LINKS_SETTING, true);
        }
        return false;
    }
}
