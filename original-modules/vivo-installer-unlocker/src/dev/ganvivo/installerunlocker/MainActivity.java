package dev.ganvivo.installerunlocker;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 安装免检自由装设置与说明页（零设备文件、免重启开关，适配折叠屏内外屏）。
 */
public final class MainActivity extends Activity {

    private static final String PERM_WRITE_SECURE = "android.permission.WRITE_SECURE_SETTINGS";
    private static final String GRANT_CMD =
            "adb shell pm grant dev.ganvivo.installerunlocker android.permission.WRITE_SECURE_SETTINGS";

    private static final int BG_CANVAS = Color.parseColor("#0D1117");
    private static final int BG_CARD = Color.parseColor("#161B22");
    private static final int BORDER_CARD = Color.parseColor("#263042");
    private static final int TEXT_PRIMARY = Color.parseColor("#F1F5F9");
    private static final int TEXT_SECONDARY = Color.parseColor("#94A3B8");
    private static final int ACCENT_GREEN = Color.parseColor("#34D399");
    private static final int ACCENT_BLUE = Color.parseColor("#38BDF8");
    private static final int ACCENT_AMBER = Color.parseColor("#FBBF24");

    private boolean mCanWriteSecure;
    private LinearLayout mContent;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        mCanWriteSecure = checkSelfPermission(PERM_WRITE_SECURE) == PackageManager.PERMISSION_GRANTED;

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG_CANVAS);
        scroll.setVerticalScrollBarEnabled(false);

        FrameLayout center = new FrameLayout(this);
        center.setLayoutParams(new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        int screenW = getResources().getDisplayMetrics().widthPixels;
        int maxW = dp(600);
        int targetW = screenW > maxW ? maxW : ViewGroup.LayoutParams.MATCH_PARENT;

        mContent = new LinearLayout(this);
        mContent.setOrientation(LinearLayout.VERTICAL);
        FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(targetW, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.gravity = Gravity.CENTER_HORIZONTAL;
        mContent.setLayoutParams(rlp);

        final int hPad = dp(18);
        mContent.setPadding(hPad, dp(24), hPad, dp(28));
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = insets.getInsets(WindowInsets.Type.statusBars()).top;
            int bottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
            mContent.setPadding(hPad, top + dp(16), hPad, bottom + dp(24));
            return insets;
        });

        renderUi();

        center.addView(mContent);
        scroll.addView(center);
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        mCanWriteSecure = checkSelfPermission(PERM_WRITE_SECURE) == PackageManager.PERMISSION_GRANTED;
        if (mContent != null) {
            renderUi();
        }
    }

    private void renderUi() {
        mContent.removeAllViews();

        TextView title = new TextView(this);
        title.setText("安装免检自由装 " + LibXposedEntry.VERSION);
        title.setTextColor(TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        mContent.addView(title);

        TextView sub = new TextView(this);
        sub.setText("安装与取消由系统处理。系统要求确认时，请手动选择。");
        sub.setTextColor(ACCENT_GREEN);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        sub.setPadding(0, dp(6), 0, dp(16));
        mContent.addView(sub);

        mContent.addView(buildScopeCard());
        mContent.addView(spacer(14));
        mContent.addView(buildSwitchesCard());
        mContent.addView(spacer(14));
        mContent.addView(buildPermissionCard());
    }

    private View buildScopeCard() {
        LinearLayout card = makeCard();
        card.addView(makeSectionTitle("LSPosed 作用域（缺一不可防补刀）", ACCENT_BLUE));
        String[][] targets = new String[][]{
                {LibXposedEntry.PKG_INSTALLER, "软件包安装程序（跳过检查/等待/认证）"},
                {LibXposedEntry.PKG_IQOO_SECURE, "i管家（阻断引擎查杀与事后弹窗）"},
                {LibXposedEntry.PKG_SAFECENTER, "安全中心（彻底禁用隔离箱写入与引导）"}
        };
        for (int i = 0; i < targets.length; i++) {
            String ver = getPackageVersionOrNull(targets[i][0]);
            TextView tv = new TextView(this);
            tv.setText("• " + targets[i][1] + "\n   " + targets[i][0]
                    + (ver != null ? "（v" + ver + "）" : "（未检测到）"));
            tv.setTextColor(ver != null ? TEXT_PRIMARY : ACCENT_AMBER);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            tv.setLineSpacing(dp(2), 1.0f);
            tv.setPadding(0, i == 0 ? dp(8) : dp(10), 0, 0);
            card.addView(tv);
        }
        return card;
    }

    private View buildSwitchesCard() {
        LinearLayout card = makeCard();
        card.addView(makeSectionTitle("功能开关（Settings.Global 实时读取）", ACCENT_BLUE));

        addSwitchRow(card,
                FeatureSwitches.KEY_BYPASS_RISK,
                "彻底拦截病毒 / 风控 / 密码",
                "屏蔽商店风控接口、i管家多引擎扫描与本地 AI 检测，跳过 vivo 密码/指纹验证、禁止安装卡片及事后查毒弹窗");

        addSwitchRow(card,
                FeatureSwitches.KEY_DISABLE_QUARANTINE,
                "彻底禁用安全中心隔离箱",
                "隐藏“移入隔离箱”选项、拦截安装后移入隔离箱及引导弹窗（保留手动移出已有隔离应用的能力）");

        return card;
    }

    private void addSwitchRow(LinearLayout parent, final String key, String label, String desc) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(12), 0, dp(2));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
        tlp.setMarginEnd(dp(12));
        texts.setLayoutParams(tlp);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(label);
        tvTitle.setTextColor(TEXT_PRIMARY);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        texts.addView(tvTitle);

        TextView tvDesc = new TextView(this);
        tvDesc.setText(desc);
        tvDesc.setTextColor(TEXT_SECONDARY);
        tvDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvDesc.setLineSpacing(dp(2), 1.0f);
        tvDesc.setPadding(0, dp(2), 0, 0);
        texts.addView(tvDesc);

        final Switch sw = new Switch(this);
        sw.setChecked(FeatureSwitches.isEnabled(this, key));
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (!FeatureSwitches.trySetEnabled(MainActivity.this, key, isChecked)) {
                sw.setChecked(FeatureSwitches.isEnabled(MainActivity.this, key));
                Toast.makeText(MainActivity.this,
                        "当前无 WRITE_SECURE_SETTINGS 权限；所有开关默认全部开启，如需 App 内修改请先用 ADB 授权",
                        Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(MainActivity.this,
                        "已更新，下次安装立即生效", Toast.LENGTH_SHORT).show();
            }
        });

        row.addView(texts);
        row.addView(sw);
        parent.addView(row);
    }

    private View buildPermissionCard() {
        LinearLayout card = makeCard();
        card.addView(makeSectionTitle(
                mCanWriteSecure ? "App 内改写权限：已就绪" : "可选：App 内修改开关授权",
                mCanWriteSecure ? ACCENT_GREEN : ACCENT_AMBER));

        TextView tv = new TextView(this);
        tv.setTextColor(TEXT_SECONDARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setLineSpacing(dp(2), 1.0f);
        tv.setPadding(0, dp(8), 0, 0);
        if (mCanWriteSecure) {
            tv.setText("已获得 WRITE_SECURE_SETTINGS，可直接点击上方开关免重启切换。\n日志标签：" + Logx.TAG + "（仅 logcat）。");
        } else {
            tv.setText("不授权也完全不影响使用（全部功能默认开启）。\n"
                    + "如需在 App 内切换开关，可执行一次（点此文字复制）：\n"
                    + GRANT_CMD + "\n\n日志标签：" + Logx.TAG + "（仅 logcat）。");
            tv.setOnClickListener(v -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("grant_cmd", GRANT_CMD));
                    Toast.makeText(this, "已复制授权命令", Toast.LENGTH_SHORT).show();
                }
            });
        }
        card.addView(tv);
        return card;
    }

    private String getPackageVersionOrNull(String pkg) {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(pkg, 0);
            return pi != null ? pi.versionName : null;
        } catch (PackageManager.NameNotFoundException ignored) {
            return null;
        }
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(BG_CARD);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), BORDER_CARD);
        card.setBackground(bg);
        return card;
    }

    private TextView makeSectionTitle(String text, int color) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        return tv;
    }

    private View spacer(int heightDp) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp)));
        return v;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
