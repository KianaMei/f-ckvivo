package dev.ganvivo.vivoworkbench;

import android.app.Activity;
import android.app.StatusBarManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.function.Consumer;

/**
 * OriginOS 交互工具箱控制面板（无危险权限、不写外部文件）。
 * 1. 提供一键添加控制中心「打开工作台」磁贴按钮；
 * 2. 展示 5 大合体模块的实时开关状态与作用域清单；授权 WRITE_SECURE_SETTINGS 后可直接点击切换。
 */
public final class MainActivity extends Activity {

    private boolean mUpdatingUi;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#0E1116"));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        root.setPadding(pad, dp(44), pad, dp(36));

        TextView title = new TextView(this);
        title.setText("OriginOS 交互工具箱 " + LibXposedEntry.VERSION);
        title.setTextColor(Color.parseColor("#F1F5F9"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        root.addView(title);

        boolean canWrite = checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS")
                == PackageManager.PERMISSION_GRANTED;

        TextView sub = new TextView(this);
        sub.setText("五合一轻量 OriginOS 系统微调 · 零 system_server 作用域 · "
                + (canWrite ? "应用内开关已就绪" : "只读状态（授权 WRITE_SECURE_SETTINGS 可直切）"));
        sub.setTextColor(Color.parseColor(canWrite ? "#34D399" : "#93C5FD"));
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        sub.setPadding(0, dp(6), 0, dp(16));
        root.addView(sub);

        if (Build.VERSION.SDK_INT >= 33) {
            Button addTileBtn = new Button(this);
            addTileBtn.setText("一键添加「打开工作台」磁贴到控制中心");
            addTileBtn.setTextColor(Color.parseColor("#0D1B16"));
            addTileBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            addTileBtn.setAllCaps(false);
            addTileBtn.setGravity(Gravity.CENTER);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.parseColor("#7FC8A9"));
            bg.setCornerRadius(dp(12));
            addTileBtn.setBackground(bg);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
            lp.bottomMargin = dp(16);
            addTileBtn.setLayoutParams(lp);
            addTileBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    requestAddWorkbenchTile();
                }
            });
            root.addView(addTileBtn);
        }

        addFeatureCard(root,
                "1. 原子工作台 · 外屏四分屏 · 扇形最近任务",
                "作用域：systemui / recents / launcher2（改开关需重启对应进程生效）",
                "外屏解锁工作台与小窗菜单入口、进入只开当前应用、外屏四分屏（2→4 槽与合盖保活）、底栏扇形卡片左右滑删 + 过滤僵尸任务 + 堆叠态启动动画修复。",
                FeatureSwitches.KEY_WORKBENCH);

        addFeatureCard(root,
                "2. 小窗无极自由调比例",
                "作用域：com.android.systemui（新开小窗免重启立即生效）",
                "左右边单独调宽、底边单独调高、左下/右下角独立自由调任意宽高比，松手通过系统原生 TRANSIT 1510 真实重排，保留迷你挂起窗与下拉全屏。",
                FeatureSwitches.KEY_FREEFORM_RESIZE);

        addFeatureCard(root,
                "3. 纯净三指截屏",
                "作用域：com.vivo.smartshot（下次三指长按免重启立即生效）",
                "三指长按 600ms 跳过 3dp 引导条窗口直接唤醒无预设框区域截屏，彻底杜绝 0 像素容差误截成一条线，保留原厂 9151 线性马达震动。",
                FeatureSwitches.KEY_SMARTSHOT_CLEAN);

        addFeatureCard(root,
                "4. 文件库动作栏扩展（VPortal Plus）",
                "作用域：com.vivo.vportal（下次选中文件免重启立即生效）",
                "在 vivo 文件库选中动作栏保留原生「分享」，追加「在图库中打开」「在文件管理器中打开」与「删除…」。",
                FeatureSwitches.KEY_VPORTAL);

        addFeatureCard(root,
                "5. vivo 输入法 Pro 增强",
                "作用域：com.vivo.ai.ime.nex 仅主进程（支持 3.9.5 / 3.9.3 双版本）",
                "英文 26 键长按 M 出 /、顶栏槽位 5→6 且常驻「文本编辑」不再置灰、第三方输入框触控板发送标准 DPAD 方向键与长按选字。",
                FeatureSwitches.KEY_VIVO_IME);

        TextView footer = new TextView(this);
        footer.setTextColor(Color.parseColor("#94A3B8"));
        footer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        footer.setLineSpacing(dp(3), 1.0f);
        footer.setPadding(dp(4), dp(8), dp(4), 0);
        footer.setText(
                "LSPosed 配置提示（包名 dev.ganvivo.vivoworkbench）：\n"
                + "• 勾选以上 6 个作用域（绝不需要勾选 system / 系统框架）；\n"
                + "• 启用并合并生效后，可卸载旧独立包：freeformresize / smartshotclean / vivoportal / vivoime。\n"
                + "• 统一日志标签：VivoWorkbench（仅 logcat，不写设备文件）。"
        );
        root.addView(footer);

        scroll.addView(root);
        setContentView(scroll);
    }

    private void addFeatureCard(LinearLayout parent, final String name, String scopeLine,
            String desc, final String settingKey) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#161B22"));
        bg.setStroke(dp(1), Color.parseColor("#263040"));
        bg.setCornerRadius(dp(14));
        card.setBackground(bg);
        int p = dp(14);
        card.setPadding(p, p, p, p);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = dp(12);
        card.setLayoutParams(clp);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(name);
        tvTitle.setTextColor(Color.parseColor("#F1F5F9"));
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f);
        tvTitle.setLayoutParams(tlp);
        header.addView(tvTitle);

        final Switch sw = new Switch(this);
        mUpdatingUi = true;
        sw.setChecked(FeatureSwitches.isEnabled(this, settingKey));
        mUpdatingUi = false;
        sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                if (mUpdatingUi) {
                    return;
                }
                if (FeatureSwitches.trySetEnabled(MainActivity.this, settingKey, isChecked)) {
                    Toast.makeText(MainActivity.this,
                            name + (isChecked ? "：已开启" : "：已关闭"),
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                // 无 WRITE_SECURE_SETTINGS 权限时还原视图并复制 shell 切换命令
                mUpdatingUi = true;
                sw.setChecked(!isChecked);
                mUpdatingUi = false;
                String cmd = "settings put global " + settingKey + " " + (isChecked ? "1" : "0");
                copyToClipboard(cmd);
                Toast.makeText(MainActivity.this,
                        "未授予 WRITE_SECURE_SETTINGS，已复制命令：" + cmd,
                        Toast.LENGTH_LONG).show();
            }
        });
        header.addView(sw);
        card.addView(header);

        TextView tvScope = new TextView(this);
        tvScope.setText(scopeLine);
        tvScope.setTextColor(Color.parseColor("#7FC8A9"));
        tvScope.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvScope.setPadding(0, dp(4), 0, dp(6));
        card.addView(tvScope);

        TextView tvDesc = new TextView(this);
        tvDesc.setText(desc);
        tvDesc.setTextColor(Color.parseColor("#CBD5E1"));
        tvDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvDesc.setLineSpacing(dp(2), 1.0f);
        card.addView(tvDesc);

        parent.addView(card);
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

    private void requestAddWorkbenchTile() {
        if (Build.VERSION.SDK_INT < 33) {
            return;
        }
        try {
            StatusBarManager sbm = getSystemService(StatusBarManager.class);
            if (sbm == null) {
                Toast.makeText(this, "无法获取控制中心服务，请在控制中心编辑页手动添加", Toast.LENGTH_SHORT).show();
                return;
            }
            ComponentName cn = new ComponentName(this, WorkbenchTileService.class);
            int iconRes = getResources().getIdentifier(
                    "ic_tile_workbench", "drawable", getPackageName());
            Icon icon = Icon.createWithResource(this,
                    iconRes != 0 ? iconRes : android.R.drawable.ic_menu_view);
            sbm.requestAddTileService(cn, "打开工作台", icon, getMainExecutor(), new Consumer<Integer>() {
                @Override
                public void accept(Integer resultCode) {
                    int code = resultCode == null ? -1 : resultCode.intValue();
                    if (code == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED) {
                        Toast.makeText(MainActivity.this, "已添加「打开工作台」磁贴", Toast.LENGTH_SHORT).show();
                    } else if (code == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
                        Toast.makeText(MainActivity.this, "控制中心中已存在「打开工作台」磁贴", Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(MainActivity.this, "请在控制中心编辑页手动拖出「打开工作台」", Toast.LENGTH_SHORT).show();
                    }
                }
            });
        } catch (Throwable t) {
            Logx.w("MainActivity: requestAddTileService failed", t);
            Toast.makeText(this, "请在控制中心编辑页手动添加「打开工作台」", Toast.LENGTH_SHORT).show();
        }
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }
}
