package dev.ganvivo.smartshotclean;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public final class MainActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#0D1117"));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, dp(48), pad, dp(32));

        TextView title = new TextView(this);
        title.setText("纯净三指截屏 " + LibXposedEntry.VERSION);
        title.setTextColor(Color.parseColor("#F1F5F9"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        root.addView(title);

        boolean enabled = true;
        try {
            enabled = Settings.Global.getInt(getContentResolver(),
                    SmartShotCleanHooks.SETTING_ENABLED, 1) != 0;
        } catch (Throwable ignored) {
        }

        TextView sub = new TextView(this);
        sub.setText("纯 com.vivo.smartshot 作用域 · 零混淆 · 免重启 · 当前开关："
                + (enabled ? "已开启" : "已关闭"));
        sub.setTextColor(Color.parseColor(enabled ? "#34D399" : "#F87171"));
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        sub.setPadding(0, dp(6), 0, dp(18));
        root.addView(sub);

        TextView body = new TextView(this);
        body.setTextColor(Color.parseColor("#CBD5E1"));
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        body.setLineSpacing(dp(4), 1.0f);
        body.setText(
                "请在 LSPosed 管理器中启用本模块，并仅勾选：\n"
                + "• 超级截屏（com.vivo.smartshot）\n"
                + "（无需勾选系统框架、无需重启手机，下次三指长按立即生效）\n\n"
                + "修复效果：\n"
                + "• 三指长按 600ms 后直接以无预设框状态干净唤醒区域截屏\n"
                + "• 跳过原厂 3dp 引导条窗口，彻底消除因 0 像素容差/手抖/切指针导致的“莫名截成一条线”\n"
                + "• 保留原厂 9151 线性马达震动反馈与全部锁屏/禁截屏保护\n"
                + "• 不影响三指下滑全屏截屏、三指上滑分屏、长截屏与录屏\n\n"
                + "临时免重启关闭/恢复（下次三指长按立即生效）：\n"
                + "settings put global ganvivo_smartshot_clean_wake 0 / 1\n\n"
                + "日志标签：VivoSmartShotClean（仅 logcat，不写设备文件）。"
        );
        root.addView(body);

        scroll.addView(root);
        setContentView(scroll);
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
