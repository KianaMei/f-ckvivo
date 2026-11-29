package dev.ganvivo.imagingunlocker;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * OriginOS 影像全解封主界面（OriginOS 7 浅色瓷白发布级 UI，适配折叠屏内外屏，零设备文件）。
 */
public final class MainActivity extends Activity {

    private static final String STATE_TAB = "selected_tab";
    private static final String STATE_GUIDE_FILTER = "guide_filter";

    private static final int TAB_CAMERA = 0;
    private static final int TAB_GALLERY = 1;
    private static final int TAB_GUIDE = 2;

    private static final int FILTER_ALL = 0;
    private static final int FILTER_GALLERY = 1;
    private static final int FILTER_CAMERA = 2;

    private static final String PKG_CAMERA = "com.android.camera";
    private static final String PKG_GALLERY = "com.vivo.gallery";
    private static final String PERM_WRITE_SECURE = "android.permission.WRITE_SECURE_SETTINGS";

    private int mSelectedTab = TAB_CAMERA;
    private int mGuideFilter = FILTER_ALL;
    private boolean mCanWriteSecure;

    private TextView mHeroStatusBadge;
    private TextView mHeroHeadline;
    private TextView[] mSegmentTabs;
    private LinearLayout mContentContainer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            mSelectedTab = savedInstanceState.getInt(STATE_TAB, TAB_CAMERA);
            mGuideFilter = savedInstanceState.getInt(STATE_GUIDE_FILTER, FILTER_ALL);
        }

        mCanWriteSecure = checkSelfPermission(PERM_WRITE_SECURE) == PackageManager.PERMISSION_GRANTED;

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(UiKit.BG_CANVAS);
        scroll.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        scroll.setVerticalScrollBarEnabled(false);

        FrameLayout centerWrap = new FrameLayout(this);
        centerWrap.setLayoutParams(new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        int screenW = getResources().getDisplayMetrics().widthPixels;
        int maxContentW = UiKit.dp(this, 620);
        int targetW = screenW > maxContentW ? maxContentW : ViewGroup.LayoutParams.MATCH_PARENT;

        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(targetW, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.gravity = Gravity.CENTER_HORIZONTAL;
        root.setLayoutParams(rlp);

        final int hPad = UiKit.dp(this, 18);
        root.setPadding(hPad, UiKit.dp(this, 16), hPad, UiKit.dp(this, 32));

        // 动态适配状态栏与手势导航栏安全区
        scroll.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int top = insets.getInsets(WindowInsets.Type.statusBars()).top;
                int bottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
                root.setPadding(hPad, top + UiKit.dp(MainActivity.this, 12),
                        hPad, bottom + UiKit.dp(MainActivity.this, 28));
                return insets;
            }
        });

        root.addView(buildTopBar());
        root.addView(buildHeroCard());
        root.addView(buildSegmentedTabs());

        mContentContainer = new LinearLayout(this);
        mContentContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(mContentContainer);

        centerWrap.addView(root);
        scroll.addView(centerWrap);
        setContentView(scroll);
        configureSystemBars();
        scroll.requestApplyInsets();

        refreshHeroSummary();
        renderActiveTab();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_TAB, mSelectedTab);
        outState.putInt(STATE_GUIDE_FILTER, mGuideFilter);
    }

    private void configureSystemBars() {
        try {
            Window win = getWindow();
            if (win == null) {
                return;
            }
            win.setDecorFitsSystemWindows(false);
            win.setStatusBarColor(Color.TRANSPARENT);
            win.setNavigationBarColor(Color.TRANSPARENT);
            View decor = win.getDecorView();
            WindowInsetsController ctrl = decor != null ? decor.getWindowInsetsController() : null;
            if (ctrl == null) {
                ctrl = win.getInsetsController();
            }
            if (ctrl != null) {
                int lightFlags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctrl.setSystemBarsAppearance(lightFlags, lightFlags);
            }
        } catch (Throwable ignored) {
        }
    }

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = UiKit.dp(this, 14);
        bar.setLayoutParams(lp);

        UiKit.VectorIconView logo = new UiKit.VectorIconView(this, UiKit.ICON_APERTURE, UiKit.ACCENT_BLUE);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(UiKit.dp(this, 28), UiKit.dp(this, 28));
        logoLp.rightMargin = UiKit.dp(this, 10);
        logo.setLayoutParams(logoLp);
        bar.addView(logo);

        TextView title = new TextView(this);
        title.setText("OriginOS 影像增强");
        title.setTextColor(UiKit.TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(UiKit.FONT_MEDIUM);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        title.setLayoutParams(tlp);
        bar.addView(title);

        TextView aboutBtn = new TextView(this);
        aboutBtn.setText("关于");
        aboutBtn.setTextColor(UiKit.TEXT_SECONDARY);
        aboutBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        aboutBtn.setTypeface(UiKit.FONT_MEDIUM);
        aboutBtn.setGravity(Gravity.CENTER);
        aboutBtn.setPadding(UiKit.dp(this, 13), UiKit.dp(this, 6), UiKit.dp(this, 13), UiKit.dp(this, 6));
        aboutBtn.setBackground(UiKit.rippleRounded(this, UiKit.BG_SURFACE, UiKit.RIPPLE_LIGHT,
                999f, 1f, UiKit.STROKE_SUBTLE));
        aboutBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAboutDialog();
            }
        });
        bar.addView(aboutBtn);

        return bar;
    }

    private View buildHeroCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.gradientRoundedRect(this,
                UiKit.BG_HERO_START, UiKit.BG_HERO_END, 24f, 1f, 0xFFE2EAF8));
        card.setElevation(UiKit.dpf(this, 2f));
        card.setOutlineAmbientShadowColor(0x181E3A8A);
        card.setOutlineSpotShadowColor(0x181E3A8A);
        int pad = UiKit.dp(this, 18);
        card.setPadding(pad, UiKit.dp(this, 16), pad, UiKit.dp(this, 16));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = UiKit.dp(this, 14);
        card.setLayoutParams(clp);

        // 顶部状态与机型徽章行
        LinearLayout badgeRow = new LinearLayout(this);
        badgeRow.setOrientation(LinearLayout.HORIZONTAL);
        badgeRow.setGravity(Gravity.CENTER_VERTICAL);

        mHeroStatusBadge = UiKit.createBadge(this, "已开启 7 / 7 项",
                UiKit.ACCENT_EMERALD, UiKit.ACCENT_EMERALD_BG, 11.5f, 10f, 4f);
        badgeRow.addView(mHeroStatusBadge);

        View spacer = new View(this);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        badgeRow.addView(spacer);

        TextView modelBadge = UiKit.createBadge(this, friendlyDeviceName(),
                UiKit.TEXT_SECONDARY, 0x99FFFFFF, 11.5f, 10f, 4f);
        badgeRow.addView(modelBadge);
        card.addView(badgeRow);

        // 主标题与简洁说明
        mHeroHeadline = new TextView(this);
        mHeroHeadline.setText("原厂影像特性已全面解锁");
        mHeroHeadline.setTextColor(UiKit.TEXT_PRIMARY);
        mHeroHeadline.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        mHeroHeadline.setTypeface(UiKit.FONT_MEDIUM);
        mHeroHeadline.setPadding(0, UiKit.dp(this, 12), 0, UiKit.dp(this, 4));
        card.addView(mHeroHeadline);

        TextView sub = new TextView(this);
        sub.setText("精准适配本机原生硬件能力 · 调整开关后重开相机或相册即可生效");
        sub.setTextColor(UiKit.TEXT_SECONDARY);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        sub.setLineSpacing(UiKit.dpf(this, 2f), 1f);
        sub.setPadding(0, 0, 0, UiKit.dp(this, 14));
        card.addView(sub);

        // 快捷打开相机 / 相册按钮行
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        View openCam = buildQuickLaunchButton("打开原厂相机", UiKit.ICON_CAMERA_MINI,
                UiKit.ACCENT_BLUE, UiKit.BG_SURFACE, 0xFFD9E4FF, PKG_CAMERA);
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, UiKit.dp(this, 42), 1f);
        b1.rightMargin = UiKit.dp(this, 10);
        openCam.setLayoutParams(b1);
        btnRow.addView(openCam);

        View openGal = buildQuickLaunchButton("打开原厂相册", UiKit.ICON_GALLERY_MINI,
                UiKit.ACCENT_VIOLET, UiKit.BG_SURFACE, 0xFFE5DBFF, PKG_GALLERY);
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, UiKit.dp(this, 42), 1f);
        openGal.setLayoutParams(b2);
        btnRow.addView(openGal);

        card.addView(btnRow);

        // 仅在未授予配置写入权限时展示温和引导条
        if (!mCanWriteSecure) {
            LinearLayout permBar = new LinearLayout(this);
            permBar.setOrientation(LinearLayout.HORIZONTAL);
            permBar.setGravity(Gravity.CENTER_VERTICAL);
            permBar.setBackground(UiKit.roundedRect(this, UiKit.ACCENT_AMBER_BG, 14f, 1f, 0xFFF7DEC0));
            permBar.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 9), UiKit.dp(this, 10), UiKit.dp(this, 9));
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            plp.topMargin = UiKit.dp(this, 12);
            permBar.setLayoutParams(plp);

            TextView tip = new TextView(this);
            tip.setText("当前为默认全开态，授予配置权限即可在应用内直切开关");
            tip.setTextColor(UiKit.ACCENT_AMBER);
            tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            tip.setLineSpacing(UiKit.dpf(this, 1.5f), 1f);
            LinearLayout.LayoutParams tipLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tipLp.rightMargin = UiKit.dp(this, 8);
            tip.setLayoutParams(tipLp);
            permBar.addView(tip);

            TextView copyBtn = new TextView(this);
            copyBtn.setText("复制指令");
            copyBtn.setTextColor(UiKit.ACCENT_AMBER);
            copyBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            copyBtn.setTypeface(UiKit.FONT_MEDIUM);
            copyBtn.setPadding(UiKit.dp(this, 10), UiKit.dp(this, 5), UiKit.dp(this, 10), UiKit.dp(this, 5));
            copyBtn.setBackground(UiKit.rippleRounded(this, Color.WHITE, UiKit.RIPPLE_LIGHT,
                    999f, 1f, 0xFFF2CFA4));
            copyBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    String cmd = "pm grant " + getPackageName() + " " + PERM_WRITE_SECURE;
                    copyToClipboard(cmd);
                    Toast.makeText(MainActivity.this, "已复制授权指令，在终端执行一次即可", Toast.LENGTH_SHORT).show();
                }
            });
            permBar.addView(copyBtn);
            card.addView(permBar);
        }

        return card;
    }

    private View buildQuickLaunchButton(String label, int iconType, int accent,
            int fillColor, int borderColor, final String targetPkg) {
        LinearLayout btn = new LinearLayout(this);
        btn.setOrientation(LinearLayout.HORIZONTAL);
        btn.setGravity(Gravity.CENTER);
        btn.setBackground(UiKit.rippleRounded(this, fillColor, UiKit.RIPPLE_BLUE, 14f, 1f, borderColor));
        btn.setClickable(true);
        btn.setFocusable(true);

        UiKit.VectorIconView icon = new UiKit.VectorIconView(this, iconType, accent);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(UiKit.dp(this, 17), UiKit.dp(this, 17));
        ilp.rightMargin = UiKit.dp(this, 6);
        icon.setLayoutParams(ilp);
        btn.addView(icon);

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(accent);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tv.setTypeface(UiKit.FONT_MEDIUM);
        btn.addView(tv);

        btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                launchTargetApp(targetPkg);
            }
        });
        return btn;
    }

    private View buildSegmentedTabs() {
        LinearLayout track = new LinearLayout(this);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setBackground(UiKit.roundedRect(this, UiKit.BG_SEGMENT_TRACK, 16f, 0f, 0));
        int p = UiKit.dp(this, 4);
        track.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 44));
        lp.bottomMargin = UiKit.dp(this, 14);
        track.setLayoutParams(lp);

        String[] labels = new String[] { "相机增强", "相册增强", "功能入口" };
        mSegmentTabs = new TextView[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            TextView tab = new TextView(this);
            tab.setText(labels[i]);
            tab.setGravity(Gravity.CENTER);
            tab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            tab.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            tab.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    selectTab(index);
                }
            });
            mSegmentTabs[i] = tab;
            track.addView(tab);
        }
        updateSegmentStyles();
        return track;
    }

    private void selectTab(int index) {
        if (mSelectedTab == index) {
            return;
        }
        mSelectedTab = index;
        updateSegmentStyles();
        renderActiveTab();
    }

    private void updateSegmentStyles() {
        if (mSegmentTabs == null) {
            return;
        }
        for (int i = 0; i < mSegmentTabs.length; i++) {
            boolean active = (i == mSelectedTab);
            TextView tab = mSegmentTabs[i];
            tab.setTextColor(active ? UiKit.TEXT_PRIMARY : UiKit.TEXT_SECONDARY);
            tab.setTypeface(active ? UiKit.FONT_MEDIUM : UiKit.FONT_REGULAR);
            if (active) {
                tab.setBackground(UiKit.roundedRect(this, UiKit.BG_SURFACE, 12f, 0f, 0));
                tab.setElevation(UiKit.dpf(this, 1.5f));
            } else {
                tab.setBackground(null);
                tab.setElevation(0f);
            }
        }
    }

    private void renderActiveTab() {
        mContentContainer.removeAllViews();
        if (mSelectedTab == TAB_CAMERA) {
            renderFeatureList(ImagingCatalog.CAMERA_GROUPS, "原厂相机",
                    "调整开关后，上滑关闭原厂相机再重新打开即可生效");
        } else if (mSelectedTab == TAB_GALLERY) {
            renderFeatureList(ImagingCatalog.GALLERY_GROUPS, "原厂相册",
                    "调整开关后，上滑关闭原厂相册再重新打开即可生效");
        } else {
            renderGuideTab();
        }
    }

    private void renderFeatureList(ImagingCatalog.FeatureGroup[] groups, String appName, String tipText) {
        for (int i = 0; i < groups.length; i++) {
            mContentContainer.addView(buildFeatureCard(groups[i], appName));
        }

        // 简洁底部提示条，附带一键直达功能入口
        LinearLayout tipCard = new LinearLayout(this);
        tipCard.setOrientation(LinearLayout.HORIZONTAL);
        tipCard.setGravity(Gravity.CENTER_VERTICAL);
        tipCard.setBackground(UiKit.rippleRounded(this, UiKit.BG_SURFACE, UiKit.RIPPLE_LIGHT,
                18f, 1f, UiKit.STROKE_CARD));
        tipCard.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 13), UiKit.dp(this, 14), UiKit.dp(this, 13));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = UiKit.dp(this, 2);
        tipCard.setLayoutParams(tlp);

        UiKit.VectorIconView infoIcon = new UiKit.VectorIconView(this, UiKit.ICON_INFO, UiKit.ACCENT_BLUE);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(UiKit.dp(this, 18), UiKit.dp(this, 18));
        ilp.rightMargin = UiKit.dp(this, 10);
        infoIcon.setLayoutParams(ilp);
        tipCard.addView(infoIcon);

        TextView tv = new TextView(this);
        tv.setText(tipText);
        tv.setTextColor(UiKit.TEXT_SECONDARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tipCard.addView(tv);

        TextView link = new TextView(this);
        link.setText("入口指南 ›");
        link.setTextColor(UiKit.ACCENT_BLUE);
        link.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        link.setTypeface(UiKit.FONT_MEDIUM);
        link.setPadding(UiKit.dp(this, 8), 0, 0, 0);
        tipCard.addView(link);

        tipCard.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mGuideFilter = (mSelectedTab == TAB_GALLERY) ? FILTER_GALLERY : FILTER_CAMERA;
                selectTab(TAB_GUIDE);
            }
        });
        mContentContainer.addView(tipCard);
    }

    private View buildFeatureCard(final ImagingCatalog.FeatureGroup group, final String appName) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.rippleRounded(this, UiKit.BG_SURFACE, UiKit.RIPPLE_LIGHT,
                22f, 1f, UiKit.STROKE_CARD));
        card.setElevation(UiKit.dpf(this, 1.2f));
        card.setOutlineAmbientShadowColor(0x120F172A);
        card.setOutlineSpotShadowColor(0x120F172A);
        int pad = UiKit.dp(this, 16);
        card.setPadding(pad, UiKit.dp(this, 15), pad, UiKit.dp(this, 13));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = UiKit.dp(this, 12);
        card.setLayoutParams(clp);

        // 顶部行：图标块 + 标题副标题 + 胶囊开关
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        FrameLayout iconBox = new FrameLayout(this);
        iconBox.setBackground(UiKit.roundedRect(this, group.accentBg, 13f, 0f, 0));
        LinearLayout.LayoutParams ibLp = new LinearLayout.LayoutParams(UiKit.dp(this, 42), UiKit.dp(this, 42));
        ibLp.rightMargin = UiKit.dp(this, 12);
        iconBox.setLayoutParams(ibLp);

        UiKit.VectorIconView icon = new UiKit.VectorIconView(this, group.iconType, group.accentColor);
        FrameLayout.LayoutParams icLp = new FrameLayout.LayoutParams(UiKit.dp(this, 22), UiKit.dp(this, 22));
        icLp.gravity = Gravity.CENTER;
        icon.setLayoutParams(icLp);
        iconBox.addView(icon);
        topRow.addView(iconBox);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tcLp.rightMargin = UiKit.dp(this, 10);
        textCol.setLayoutParams(tcLp);

        UiKit.FlowLayout titleRow = new UiKit.FlowLayout(this, 6, 4);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(group.title);
        tvTitle.setTextColor(UiKit.TEXT_PRIMARY);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        tvTitle.setTypeface(UiKit.FONT_MEDIUM);
        titleRow.addView(tvTitle);

        if (group.badgeText != null) {
            TextView badge = UiKit.createBadge(this, group.badgeText,
                    group.accentColor, group.accentBg, 10.5f, 7f, 2f);
            titleRow.addView(badge);
        }
        textCol.addView(titleRow);

        TextView tvSub = new TextView(this);
        tvSub.setText(group.subtitle);
        tvSub.setTextColor(UiKit.TEXT_SECONDARY);
        tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tvSub.setPadding(0, UiKit.dp(this, 3), 0, 0);
        textCol.addView(tvSub);
        topRow.addView(textCol);

        final UiKit.OriginSwitchView toggle = new UiKit.OriginSwitchView(this);
        toggle.setChecked(FeatureSwitches.isEnabled(this, group.settingKey), false);
        toggle.setOnToggleListener(new UiKit.OriginSwitchView.OnToggleListener() {
            @Override
            public boolean onToggle(UiKit.OriginSwitchView view, boolean targetChecked) {
                if (FeatureSwitches.trySetEnabled(MainActivity.this, group.settingKey, targetChecked)) {
                    refreshHeroSummary();
                    Toast.makeText(MainActivity.this,
                            (targetChecked ? "已开启「" : "已关闭「") + group.title + "」，重开" + appName + "生效",
                            Toast.LENGTH_SHORT).show();
                    return true;
                }
                String cmd = "settings put global " + group.settingKey + " " + (targetChecked ? "1" : "0");
                copyToClipboard(cmd);
                Toast.makeText(MainActivity.this,
                        "未授予配置写入权限，已复制单条切换指令", Toast.LENGTH_SHORT).show();
                return false;
            }
        });
        topRow.addView(toggle);
        card.addView(topRow);

        // 关键词标签行
        UiKit.FlowLayout tagsFlow = new UiKit.FlowLayout(this, 6, 6);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.topMargin = UiKit.dp(this, 12);
        tagsFlow.setLayoutParams(flp);
        for (String tag : group.tags) {
            tagsFlow.addView(UiKit.createChip(this, tag, UiKit.TEXT_SECONDARY, UiKit.BG_SURFACE_SOFT));
        }
        card.addView(tagsFlow);

        // 可折叠详情抽屉（默认收起，保持主视图清爽）
        final LinearLayout drawer = new LinearLayout(this);
        drawer.setOrientation(LinearLayout.VERTICAL);
        drawer.setVisibility(View.GONE);
        drawer.setBackground(UiKit.roundedRect(this, UiKit.BG_SURFACE_SOFT, 14f, 0f, 0));
        drawer.setPadding(UiKit.dp(this, 13), UiKit.dp(this, 11), UiKit.dp(this, 13), UiKit.dp(this, 11));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = UiKit.dp(this, 11);
        drawer.setLayoutParams(dlp);

        TextView pathLabel = new TextView(this);
        pathLabel.setText("使用入口");
        pathLabel.setTextColor(UiKit.TEXT_TERTIARY);
        pathLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        pathLabel.setTypeface(UiKit.FONT_MEDIUM);
        drawer.addView(pathLabel);

        TextView pathValue = new TextView(this);
        pathValue.setText(group.entryHint);
        pathValue.setTextColor(group.accentColor);
        pathValue.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        pathValue.setTypeface(UiKit.FONT_MEDIUM);
        pathValue.setPadding(0, UiKit.dp(this, 2), 0, UiKit.dp(this, 8));
        drawer.addView(pathValue);

        TextView detailLabel = new TextView(this);
        detailLabel.setText("包含能力");
        detailLabel.setTextColor(UiKit.TEXT_TERTIARY);
        detailLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        detailLabel.setTypeface(UiKit.FONT_MEDIUM);
        detailLabel.setPadding(0, 0, 0, UiKit.dp(this, 3));
        drawer.addView(detailLabel);

        for (String line : group.highlights) {
            TextView bullet = new TextView(this);
            bullet.setText("•  " + line);
            bullet.setTextColor(UiKit.TEXT_SECONDARY);
            bullet.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            bullet.setLineSpacing(UiKit.dpf(this, 2f), 1f);
            bullet.setPadding(0, UiKit.dp(this, 2), 0, UiKit.dp(this, 2));
            drawer.addView(bullet);
        }
        card.addView(drawer);

        // 底部轻提示：点击展开 / 收起
        final TextView expandHint = new TextView(this);
        expandHint.setText("查看使用入口与明细 ▾");
        expandHint.setTextColor(UiKit.TEXT_TERTIARY);
        expandHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        expandHint.setGravity(Gravity.END);
        expandHint.setPadding(0, UiKit.dp(this, 9), 0, 0);
        card.addView(expandHint);

        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean expanded = drawer.getVisibility() == View.VISIBLE;
                drawer.setVisibility(expanded ? View.GONE : View.VISIBLE);
                expandHint.setText(expanded ? "查看使用入口与明细 ▾" : "收起明细 ▴");
            }
        });

        return card;
    }

    private void renderGuideTab() {
        // 顶部筛选胶囊行
        UiKit.FlowLayout filterBar = new UiKit.FlowLayout(this, 8, 8);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.bottomMargin = UiKit.dp(this, 14);
        filterBar.setLayoutParams(flp);

        int totalCount = ImagingCatalog.GALLERY_ENTRIES.length + ImagingCatalog.CAMERA_ENTRIES.length;
        filterBar.addView(buildFilterChip("全部 (" + totalCount + ")", FILTER_ALL));
        filterBar.addView(buildFilterChip("原厂相册 (" + ImagingCatalog.GALLERY_ENTRIES.length + ")", FILTER_GALLERY));
        filterBar.addView(buildFilterChip("原厂相机 (" + ImagingCatalog.CAMERA_ENTRIES.length + ")", FILTER_CAMERA));
        mContentContainer.addView(filterBar);

        if (mGuideFilter == FILTER_ALL || mGuideFilter == FILTER_GALLERY) {
            mContentContainer.addView(buildGuideSectionTitle("原厂相册功能入口", "共 12 组常用路径"));
            mContentContainer.addView(buildGuideGroupCard(ImagingCatalog.GALLERY_ENTRIES,
                    UiKit.ACCENT_VIOLET, UiKit.ACCENT_VIOLET_BG));
        }

        if (mGuideFilter == FILTER_ALL || mGuideFilter == FILTER_CAMERA) {
            mContentContainer.addView(buildGuideSectionTitle("原厂相机功能入口", "共 8 组常用路径"));
            mContentContainer.addView(buildGuideGroupCard(ImagingCatalog.CAMERA_ENTRIES,
                    UiKit.ACCENT_BLUE, UiKit.ACCENT_BLUE_BG));
        }

        // 兼容说明小卡片（告知为何没有 AI 助手大模型，避免疑惑）
        LinearLayout noteCard = new LinearLayout(this);
        noteCard.setOrientation(LinearLayout.VERTICAL);
        noteCard.setBackground(UiKit.roundedRect(this, UiKit.BG_SURFACE, 18f, 1f, UiKit.STROKE_CARD));
        noteCard.setPadding(UiKit.dp(this, 15), UiKit.dp(this, 13), UiKit.dp(this, 15), UiKit.dp(this, 13));
        TextView nt = new TextView(this);
        nt.setText("温馨提示");
        nt.setTextColor(UiKit.TEXT_PRIMARY);
        nt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        nt.setTypeface(UiKit.FONT_MEDIUM);
        noteCard.addView(nt);

        TextView nb = new TextView(this);
        nb.setText("相册原生「AI 智能搜索」保持可用；X500 系列首发独占的「AI 灵感修图大模型」依赖专属云端白名单与底层固件引擎，为避免持续下载失败，本模块已主动隐藏该入口。");
        nb.setTextColor(UiKit.TEXT_SECONDARY);
        nb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        nb.setLineSpacing(UiKit.dpf(this, 2.2f), 1f);
        nb.setPadding(0, UiKit.dp(this, 4), 0, 0);
        noteCard.addView(nb);
        mContentContainer.addView(noteCard);
    }

    private View buildFilterChip(String label, final int filterValue) {
        boolean selected = (mGuideFilter == filterValue);
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(selected ? UiKit.FONT_MEDIUM : UiKit.FONT_REGULAR);
        tv.setTextColor(selected ? Color.WHITE : UiKit.TEXT_SECONDARY);
        tv.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 7), UiKit.dp(this, 14), UiKit.dp(this, 7));
        tv.setBackground(UiKit.rippleRounded(this,
                selected ? UiKit.TEXT_PRIMARY : UiKit.BG_SURFACE,
                UiKit.RIPPLE_LIGHT, 999f, selected ? 0f : 1f, UiKit.STROKE_SUBTLE));
        tv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mGuideFilter != filterValue) {
                    mGuideFilter = filterValue;
                    renderActiveTab();
                }
            }
        });
        return tv;
    }

    private View buildGuideSectionTitle(String title, String rightText) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = UiKit.dp(this, 4);
        lp.rightMargin = UiKit.dp(this, 4);
        lp.bottomMargin = UiKit.dp(this, 8);
        row.setLayoutParams(lp);

        TextView left = new TextView(this);
        left.setText(title);
        left.setTextColor(UiKit.TEXT_PRIMARY);
        left.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        left.setTypeface(UiKit.FONT_MEDIUM);
        left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(left);

        TextView right = new TextView(this);
        right.setText(rightText);
        right.setTextColor(UiKit.TEXT_TERTIARY);
        right.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        row.addView(right);
        return row;
    }

    private View buildGuideGroupCard(ImagingCatalog.EntryItem[] items, int pathColor, int pathBg) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.roundedRect(this, UiKit.BG_SURFACE, 22f, 1f, UiKit.STROKE_CARD));
        card.setElevation(UiKit.dpf(this, 1f));
        card.setOutlineAmbientShadowColor(0x100F172A);
        card.setOutlineSpotShadowColor(0x100F172A);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = UiKit.dp(this, 16);
        card.setLayoutParams(clp);

        for (int i = 0; i < items.length; i++) {
            if (i > 0) {
                card.addView(UiKit.createDivider(this, 16));
            }
            ImagingCatalog.EntryItem item = items[i];
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(UiKit.dp(this, 16), UiKit.dp(this, 14), UiKit.dp(this, 16), UiKit.dp(this, 14));

            TextView tvTitle = new TextView(this);
            tvTitle.setText(item.title);
            tvTitle.setTextColor(UiKit.TEXT_PRIMARY);
            tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            tvTitle.setTypeface(UiKit.FONT_MEDIUM);
            row.addView(tvTitle);

            // 高亮路径胶囊
            TextView tvPath = new TextView(this);
            tvPath.setText(item.path);
            tvPath.setTextColor(pathColor);
            tvPath.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            tvPath.setTypeface(UiKit.FONT_MEDIUM);
            tvPath.setPadding(UiKit.dp(this, 10), UiKit.dp(this, 4), UiKit.dp(this, 10), UiKit.dp(this, 4));
            tvPath.setBackground(UiKit.roundedRect(this, pathBg, 8f, 0f, 0));
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            plp.topMargin = UiKit.dp(this, 6);
            tvPath.setLayoutParams(plp);
            row.addView(tvPath);

            TextView tvNote = new TextView(this);
            tvNote.setText(item.note);
            tvNote.setTextColor(UiKit.TEXT_SECONDARY);
            tvNote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            tvNote.setLineSpacing(UiKit.dpf(this, 2f), 1f);
            tvNote.setPadding(0, UiKit.dp(this, 6), 0, 0);
            row.addView(tvNote);

            if (item.requirement != null) {
                TextView tvReq = new TextView(this);
                tvReq.setText("触发条件：" + item.requirement);
                tvReq.setTextColor(UiKit.ACCENT_AMBER);
                tvReq.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                tvReq.setPadding(UiKit.dp(this, 9), UiKit.dp(this, 4), UiKit.dp(this, 9), UiKit.dp(this, 4));
                tvReq.setBackground(UiKit.roundedRect(this, UiKit.ACCENT_AMBER_BG, 8f, 0f, 0));
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.topMargin = UiKit.dp(this, 6);
                tvReq.setLayoutParams(rlp);
                row.addView(tvReq);
            }

            card.addView(row);
        }

        return card;
    }

    private void refreshHeroSummary() {
        ImagingCatalog.FeatureGroup[] all = ImagingCatalog.allGroups();
        int total = all.length;
        int enabled = 0;
        for (ImagingCatalog.FeatureGroup g : all) {
            if (FeatureSwitches.isEnabled(this, g.settingKey)) {
                enabled++;
            }
        }

        if (enabled == total) {
            mHeroStatusBadge.setText("●  已开启 " + enabled + " / " + total + " 项");
            mHeroStatusBadge.setTextColor(UiKit.ACCENT_EMERALD);
            mHeroStatusBadge.setBackground(UiKit.roundedRect(this, UiKit.ACCENT_EMERALD_BG, 999f, 0f, 0));
            mHeroHeadline.setText("原厂影像特性已全面解锁");
        } else if (enabled > 0) {
            mHeroStatusBadge.setText("●  已开启 " + enabled + " / " + total + " 项");
            mHeroStatusBadge.setTextColor(UiKit.ACCENT_BLUE);
            mHeroStatusBadge.setBackground(UiKit.roundedRect(this, UiKit.ACCENT_BLUE_BG, 999f, 0f, 0));
            mHeroHeadline.setText("已自定义启用 " + enabled + " 项影像增强");
        } else {
            mHeroStatusBadge.setText("○  全部已暂停");
            mHeroStatusBadge.setTextColor(UiKit.TEXT_SECONDARY);
            mHeroStatusBadge.setBackground(UiKit.roundedRect(this, UiKit.BG_SEGMENT_TRACK, 999f, 0f, 0));
            mHeroHeadline.setText("影像增强已全部关闭");
        }
    }

    private void launchTargetApp(String pkg) {
        try {
            Intent intent = getPackageManager().getLaunchIntentForPackage(pkg);
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
                return;
            }
        } catch (Throwable ignored) {
        }
        Toast.makeText(this, "未能拉起应用，请直接从桌面打开", Toast.LENGTH_SHORT).show();
    }

    private void showAboutDialog() {
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(UiKit.roundedRect(this, UiKit.BG_SURFACE, 26f, 0f, 0));
        int pad = UiKit.dp(this, 22);
        box.setPadding(pad, pad, pad, UiKit.dp(this, 18));

        // 顶部图标与版本
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        UiKit.VectorIconView logo = new UiKit.VectorIconView(this, UiKit.ICON_APERTURE, UiKit.ACCENT_BLUE);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(UiKit.dp(this, 36), UiKit.dp(this, 36));
        llp.rightMargin = UiKit.dp(this, 12);
        logo.setLayoutParams(llp);
        header.addView(logo);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView name = new TextView(this);
        name.setText("OriginOS 影像全解封");
        name.setTextColor(UiKit.TEXT_PRIMARY);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        name.setTypeface(UiKit.FONT_MEDIUM);
        titleCol.addView(name);

        TextView ver = new TextView(this);
        ver.setText("版本 " + LibXposedEntry.VERSION + " · 适配 " + friendlyDeviceName());
        ver.setTextColor(UiKit.TEXT_TERTIARY);
        ver.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        titleCol.addView(ver);
        header.addView(titleCol);
        box.addView(header);

        // 安全与边界卡片
        LinearLayout safeBox = new LinearLayout(this);
        safeBox.setOrientation(LinearLayout.VERTICAL);
        safeBox.setBackground(UiKit.roundedRect(this, UiKit.BG_SURFACE_SOFT, 16f, 0f, 0));
        safeBox.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 12), UiKit.dp(this, 14), UiKit.dp(this, 12));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = UiKit.dp(this, 16);
        slp.bottomMargin = UiKit.dp(this, 16);
        safeBox.setLayoutParams(slp);

        LinearLayout safeTitleRow = new LinearLayout(this);
        safeTitleRow.setOrientation(LinearLayout.HORIZONTAL);
        safeTitleRow.setGravity(Gravity.CENTER_VERTICAL);
        UiKit.VectorIconView shield = new UiKit.VectorIconView(this, UiKit.ICON_SHIELD, UiKit.ACCENT_EMERALD);
        LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(UiKit.dp(this, 17), UiKit.dp(this, 17));
        shLp.rightMargin = UiKit.dp(this, 6);
        shield.setLayoutParams(shLp);
        safeTitleRow.addView(shield);

        TextView safeTitle = new TextView(this);
        safeTitle.setText("硬件安全边界与生效方式");
        safeTitle.setTextColor(UiKit.TEXT_PRIMARY);
        safeTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        safeTitle.setTypeface(UiKit.FONT_MEDIUM);
        safeTitleRow.addView(safeTitle);
        safeBox.addView(safeTitleRow);

        String[] lines = new String[] {
                "仅作用于原厂相机与原厂相册，绝不涉及系统框架，也无需重启手机。",
                "已严格排除硬件缺失与异常项：独立影像芯片、前置 4K 录像及 X500 系列独占的 AI 灵感修图大模型。",
                "已在框架内勾选「相机」与「相册」后，划掉对应应用后台重开即可体验全部功能。"
        };
        for (String line : lines) {
            TextView tv = new TextView(this);
            tv.setText("•  " + line);
            tv.setTextColor(UiKit.TEXT_SECONDARY);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
            tv.setLineSpacing(UiKit.dpf(this, 2f), 1f);
            tv.setPadding(0, UiKit.dp(this, 6), 0, 0);
            safeBox.addView(tv);
        }
        box.addView(safeBox);

        TextView closeBtn = new TextView(this);
        closeBtn.setText("我知道了");
        closeBtn.setTextColor(Color.WHITE);
        closeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        closeBtn.setTypeface(UiKit.FONT_MEDIUM);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setBackground(UiKit.rippleRounded(this, UiKit.ACCENT_BLUE, 0x33FFFFFF, 14f, 0f, 0));
        closeBtn.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 44)));
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        box.addView(closeBtn);

        ScrollView dlgScroll = new ScrollView(this);
        dlgScroll.setVerticalScrollBarEnabled(false);
        dlgScroll.addView(box);
        dialog.setContentView(dlgScroll);
        Window dw = dialog.getWindow();
        if (dw != null) {
            dw.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int screenW = getResources().getDisplayMetrics().widthPixels;
            int dlgW = Math.min(screenW - UiKit.dp(this, 40), UiKit.dp(this, 420));
            dw.setLayout(dlgW, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
    }

    private String friendlyDeviceName() {
        String model = Build.MODEL;
        if (model == null || model.trim().isEmpty()) {
            return "vivo 旗舰设备";
        }
        String m = model.trim();
        if ("V2545A".equalsIgnoreCase(m) || "PD2545".equalsIgnoreCase(m)) {
            return "vivo X Fold6";
        }
        return m;
    }

    private void copyToClipboard(String text) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("cmd", text));
            }
        } catch (Throwable ignored) {
        }
    }
}
