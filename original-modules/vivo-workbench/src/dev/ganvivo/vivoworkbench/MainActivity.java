package dev.ganvivo.vivoworkbench;

import android.app.Activity;
import android.app.StatusBarManager;
import android.content.ComponentName;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.function.Consumer;

/**
 * 原子工作台与外屏四分屏增强状态页（无危险权限、不写任何外部文件）。
 * 提供一键添加控制中心「打开工作台」磁贴按钮（Android 13+ StatusBarManager.requestAddTileService）。
 */
public final class MainActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#111418"));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, dp(48), pad, dp(36));

        TextView title = new TextView(this);
        title.setText("原子工作台增强 " + LibXposedEntry.VERSION);
        title.setTextColor(Color.parseColor("#EEF2F6"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("OriginOS 7 外屏原子工作台 + 外屏四分屏 + 控制中心磁贴（零 system_server 作用域）");
        sub.setTextColor(Color.parseColor("#7FC8A9"));
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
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
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
            lp.bottomMargin = dp(20);
            addTileBtn.setLayoutParams(lp);
            addTileBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    requestAddWorkbenchTile();
                }
            });
            root.addView(addTileBtn);
        }

        TextView body = new TextView(this);
        body.setTextColor(Color.parseColor("#C7D0DC"));
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        body.setLineSpacing(dp(4), 1.0f);
        body.setText(
                "请在 Vector 管理器中：\n"
                + "1. 启用本模块（dev.ganvivo.vivoworkbench）；\n"
                + "2. 在作用域中勾选（不含 system）：\n"
                + "   • 系统界面（com.android.systemui）\n"
                + "   • 后台近期应用（com.vivo.recents）\n"
                + "   • 系统桌面（com.bbk.launcher2）\n\n"
                + "已解锁功能：\n"
                + "【1. 原子工作台（外屏解锁 + 磁贴直达）】\n"
                + "• 控制中心磁贴「打开工作台」：外屏进外屏直板工作台，内屏进原厂内屏工作台；已在工作台内再点即退出。\n"
                + "• 仅打开当前应用：有前台/选中应用时只带入当前应用，不再自动拉回上次历史；无应用桌面进入时才恢复上次组合。\n"
                + "• 后台最近任务卡片菜单、小窗/分屏顶部小白条菜单、桌面快捷组合图标均已外屏放行。\n\n"
                + "【2. 外屏四分屏（3~4 窗，零 system_server）】\n"
                + "• 桌面多分屏选择器外屏 2 槽 → 4 槽（选满 2 个可点启动，最多选 4 个）。\n"
                + "• 外屏双/三分屏顶栏补开「添加分屏」（最多 4 窗），支持小窗拖入追加第 3~4 窗。\n"
                + "• 内屏 3~4 窗分屏合盖切外屏时保持不断开，按外屏自动重排。\n"
                + "• 说明：原厂 MultiStandardLayout 为双组 2×2 四格树，4 窗为布局引擎结构上限。\n\n"
                + "【3. 折叠屏扇形最近任务增强（FanTaskView）】\n"
                + "• 左右双向横向滑动删除卡片，带半圆法向跟手、纸牌倾角与剩余卡片弧形顺滑补位动画，同步真杀并移出最近任务。\n"
                + "• 自动过滤进程已死或已关闭的僵尸历史任务，保留仍在后台/冻结存活的应用。\n\n"
                + "日志标签：VivoWorkbench（仅输出 logcat，不写设备文件）。"
        );
        root.addView(body);

        scroll.addView(root);
        setContentView(scroll);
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
