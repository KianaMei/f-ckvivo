package dev.ganvivo.vivoworkbench;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.StatusBarManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.DialogInterface;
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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * OriginOS 交互工具箱控制面板（无危险权限、不写外部文件）。
 * 1. 提供一键添加控制中心「打开工作台」磁贴按钮；
 * 2. 提供二次确认保护的「作用域管理（需 Root）」精确 PID 重启卡片（启动期绝不调用 su）；
 * 3. 展示 6 大合体模块的实时开关状态与作用域清单；授权 WRITE_SECURE_SETTINGS 后可直接点击切换。
 */
public final class MainActivity extends Activity {

    private static final ExecutorService RESTART_EXECUTOR = Executors.newSingleThreadExecutor();

    private boolean mUpdatingUi;
    private boolean mRestartRunning;
    private final List<Button> mRestartButtons = new ArrayList<Button>();
    private TextView mRestartStatusTv;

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
        sub.setText("七合一轻量 OriginOS 系统微调 · 零 system_server 作用域 · "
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

        addScopeRestartCard(root);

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
                "7. 全应用小窗 / 分屏解锁",
                "作用域：systemui / recents / launcher2（改开关免重启，重新打开最近任务生效）",
                "最近任务长按菜单为所有应用补出「小窗」，已运行的任务可切小窗，分屏不再看应用是否声明可缩放。"
                        + "名单外的应用需先运行再切小窗（侧边栏拖未运行的仍全屏）；保留原厂密码/指纹页等安全黑名单。",
                FeatureSwitches.KEY_MW_UNLOCK);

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
                "作用域：com.vivo.ai.ime.nex 仅主进程（支持 3.9.5.2611252 / 3.9.5.2611202 / 3.9.3）",
                "英文 26 键长按 M 出 /、顶栏槽位 5→6 且常驻「文本编辑」不再置灰、第三方输入框触控板发送标准 DPAD 方向键与长按选字。",
                FeatureSwitches.KEY_VIVO_IME);

        addHomeReturnCard(root);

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

    private void addHomeReturnCard(LinearLayout parent) {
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

        TextView tvTitle = new TextView(this);
        tvTitle.setText("6. 跨页自动回图标 · 深层文件夹定位");
        tvTitle.setTextColor(Color.parseColor("#F1F5F9"));
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        card.addView(tvTitle);

        TextView tvScope = new TextView(this);
        tvScope.setText("作用域：com.bbk.launcher2 仅主进程（双独立实时开关，免重启立即生效）");
        tvScope.setTextColor(Color.parseColor("#7FC8A9"));
        tvScope.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvScope.setPadding(0, dp(4), 0, dp(6));
        card.addView(tvScope);

        TextView tvDesc = new TextView(this);
        tvDesc.setText("返回桌面时若当前页无该应用图标，第 1 帧静默翻到图标所在页直回图标；非回桌面（取消/多任务/小窗/分屏）自动静默回滚，支持内屏横屏快甩等待重绘。");
        tvDesc.setTextColor(Color.parseColor("#CBD5E1"));
        tvDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvDesc.setLineSpacing(dp(2), 1.0f);
        tvDesc.setPadding(0, 0, 0, dp(10));
        card.addView(tvDesc);

        card.addView(buildSettingToggleRow(
                "跨页自动翻页回图标",
                "当前可见页（含内屏双页 / 底栏 / Taskbar）未命中时，自动翻到图标所在桌面页",
                FeatureSwitches.KEY_HOME_AUTO_PAGE,
                true));

        card.addView(buildSettingToggleRow(
                "深层 / 小文件夹自动展开定位",
                "大文件夹深层槽位与 1×1 小文件夹静默展开并翻至应用所在页直回图标（落地保持打开态；大文件夹前排可直点图标保持原生不展开）",
                FeatureSwitches.KEY_HOME_OPEN_FOLDER,
                false));

        parent.addView(card);
    }

    private View buildSettingToggleRow(
            final String label, String hint, final String settingKey, boolean withBottomMargin) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable rbg = new GradientDrawable();
        rbg.setColor(Color.parseColor("#11161D"));
        rbg.setStroke(dp(1), Color.parseColor("#222C3A"));
        rbg.setCornerRadius(dp(10));
        row.setBackground(rbg);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        if (withBottomMargin) {
            rlp.bottomMargin = dp(8);
        }
        row.setLayoutParams(rlp);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f);
        tlp.rightMargin = dp(10);
        texts.setLayoutParams(tlp);

        TextView tvLabel = new TextView(this);
        tvLabel.setText(label);
        tvLabel.setTextColor(Color.parseColor("#E2E8F0"));
        tvLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        texts.addView(tvLabel);

        TextView tvHint = new TextView(this);
        tvHint.setText(hint);
        tvHint.setTextColor(Color.parseColor("#94A3B8"));
        tvHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tvHint.setLineSpacing(dp(2), 1.0f);
        tvHint.setPadding(0, dp(3), 0, 0);
        texts.addView(tvHint);

        row.addView(texts);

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
                            label + (isChecked ? "：已开启" : "：已关闭"),
                            Toast.LENGTH_SHORT).show();
                    return;
                }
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
        row.addView(sw);
        return row;
    }

    private void addScopeRestartCard(LinearLayout parent) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#161B22"));
        bg.setStroke(dp(1), Color.parseColor("#2E3A4D"));
        bg.setCornerRadius(dp(14));
        card.setBackground(bg);
        int p = dp(14);
        card.setPadding(p, p, p, p);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = dp(14);
        card.setLayoutParams(clp);

        TextView tvTitle = new TextView(this);
        tvTitle.setText("作用域管理（需 Root）");
        tvTitle.setTextColor(Color.parseColor("#F1F5F9"));
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        card.addView(tvTitle);

        TextView tvSub = new TextView(this);
        tvSub.setText("仅按精确 PID 重载本模块 6 个用户态作用域（绝不碰 system_server，绝不硬重启）；仅在点击确认后申请 Root。");
        tvSub.setTextColor(Color.parseColor("#94A3B8"));
        tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvSub.setLineSpacing(dp(2), 1.0f);
        tvSub.setPadding(0, dp(4), 0, dp(10));
        card.addView(tvSub);

        Button btnAll = new Button(this);
        btnAll.setText("一键重启所有作用域（6 个）");
        btnAll.setTextColor(Color.parseColor("#111827"));
        btnAll.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        btnAll.setAllCaps(false);
        btnAll.setGravity(Gravity.CENTER);
        GradientDrawable allBg = new GradientDrawable();
        allBg.setColor(Color.parseColor("#F59E0B"));
        allBg.setCornerRadius(dp(10));
        btnAll.setBackground(allBg);
        LinearLayout.LayoutParams allLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(42));
        allLp.bottomMargin = dp(10);
        btnAll.setLayoutParams(allLp);
        btnAll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmRestartAll();
            }
        });
        mRestartButtons.add(btnAll);
        card.addView(btnAll);

        // 2 列紧凑网格：单作用域快捷重启，重启非 SystemUI 作用域不闪屏
        ScopeRestarter.ScopeEntry[] scopes = ScopeRestarter.SCOPES;
        for (int i = 0; i < scopes.length; i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(8);
            row.setLayoutParams(rlp);

            row.addView(buildSingleScopeButton(scopes[i], true));
            if (i + 1 < scopes.length) {
                row.addView(buildSingleScopeButton(scopes[i + 1], false));
            }
            card.addView(row);
        }

        mRestartStatusTv = new TextView(this);
        mRestartStatusTv.setText("状态：待命（未调用 Root）。单点上方按钮可仅重载该作用域，避免闪烁状态栏。");
        mRestartStatusTv.setTextColor(Color.parseColor("#94A3B8"));
        mRestartStatusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        mRestartStatusTv.setLineSpacing(dp(2), 1.0f);
        mRestartStatusTv.setPadding(dp(2), dp(4), dp(2), 0);
        card.addView(mRestartStatusTv);

        parent.addView(card);
    }

    private Button buildSingleScopeButton(final ScopeRestarter.ScopeEntry entry, boolean isLeft) {
        Button btn = new Button(this);
        btn.setText("重启 " + entry.displayName);
        btn.setTextColor(Color.parseColor(entry.isSystemUi ? "#FCD34D" : "#E2E8F0"));
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        btn.setAllCaps(false);
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        btn.setPadding(dp(8), dp(6), dp(8), dp(6));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#1F2937"));
        bg.setStroke(dp(1), Color.parseColor(entry.isSystemUi ? "#92400E" : "#334155"));
        bg.setCornerRadius(dp(9));
        btn.setBackground(bg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, dp(38), 1.0f);
        if (isLeft) {
            lp.rightMargin = dp(4);
        } else {
            lp.leftMargin = dp(4);
        }
        btn.setLayoutParams(lp);
        btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmRestartSingle(entry);
            }
        });
        mRestartButtons.add(btn);
        return btn;
    }

    private void confirmRestartAll() {
        if (mRestartRunning) {
            return;
        }
        StringBuilder msg = new StringBuilder();
        msg.append("仅按精确 PID 重载以下 6 个用户态作用域进程（不碰 system_server、绝不硬重启）：\n\n");
        for (ScopeRestarter.ScopeEntry e : ScopeRestarter.SCOPES) {
            msg.append("• ").append(e.packageName).append("（").append(e.displayName);
            if (e.isSystemUi) {
                msg.append("，最后重启");
            }
            msg.append("）\n");
        }
        msg.append("\n期间状态栏与桌面会短暂黑屏 1~2 秒，确认继续？");

        new AlertDialog.Builder(this)
                .setTitle("确认重启全部 6 个作用域？")
                .setMessage(msg.toString())
                .setNegativeButton("取消", null)
                .setPositiveButton("确认重启", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        executeRestart(null);
                    }
                })
                .show();
    }

    private void confirmRestartSingle(final ScopeRestarter.ScopeEntry entry) {
        if (mRestartRunning || entry == null) {
            return;
        }
        String msg;
        if (entry.isSystemUi) {
            msg = "将通过 Root 仅按精确 PID 重启 " + entry.packageName
                    + "（不碰 system_server、绝不硬重启）。\n\n期间状态栏会短暂黑屏 1~2 秒，确认继续？";
        } else {
            msg = "将通过 Root 仅按精确 PID 重启 " + entry.packageName
                    + "（含其 :子进程），不触碰 SystemUI 与 system_server。\n\n说明：" + entry.hint;
        }
        new AlertDialog.Builder(this)
                .setTitle("确认重启「" + entry.displayName + "」？")
                .setMessage(msg)
                .setNegativeButton("取消", null)
                .setPositiveButton("确认重启", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        executeRestart(entry);
                    }
                })
                .show();
    }

    private void executeRestart(final ScopeRestarter.ScopeEntry singleTarget) {
        if (mRestartRunning) {
            return;
        }
        mRestartRunning = true;
        setRestartButtonsEnabled(false);
        if (mRestartStatusTv != null) {
            mRestartStatusTv.setTextColor(Color.parseColor("#FBBF24"));
            mRestartStatusTv.setText(singleTarget == null
                    ? "状态：正在检查 Root 并依次按精确 PID 重启 6 个作用域…"
                    : "状态：正在检查 Root 并按精确 PID 重启 " + singleTarget.displayName + "…");
        }
        RESTART_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                final ScopeRestarter.RestartResult result = singleTarget == null
                        ? ScopeRestarter.restartAllScopes()
                        : ScopeRestarter.restartSingleScope(singleTarget.packageName);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        mRestartRunning = false;
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        setRestartButtonsEnabled(true);
                        String summary = result.formatSummary();
                        if (mRestartStatusTv != null) {
                            int color;
                            if (!result.rootGranted) {
                                color = Color.parseColor("#F87171");
                            } else if (result.timedOut || !result.failedDetails.isEmpty()
                                    || (result.errorMessage != null && !result.errorMessage.isEmpty())) {
                                color = Color.parseColor("#FBBF24");
                            } else {
                                color = Color.parseColor("#34D399");
                            }
                            mRestartStatusTv.setTextColor(color);
                            mRestartStatusTv.setText("状态：" + summary);
                        }
                        Toast.makeText(MainActivity.this,
                                !result.rootGranted
                                        ? "未获得 Root 权限，请在 KernelSU / Magisk 中授权"
                                        : (result.totalKilled > 0
                                                ? "已按精确 PID 重启 " + result.totalKilled + " 个进程"
                                                : "目标作用域当前未运行"),
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void setRestartButtonsEnabled(boolean enabled) {
        float alpha = enabled ? 1.0f : 0.45f;
        for (Button btn : mRestartButtons) {
            btn.setEnabled(enabled);
            btn.setAlpha(alpha);
        }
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
