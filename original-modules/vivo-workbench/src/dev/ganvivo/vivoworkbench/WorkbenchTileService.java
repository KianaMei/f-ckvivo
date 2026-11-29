package dev.ganvivo.vivoworkbench;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * 通知栏 / 控制中心快捷磁贴：「打开工作台」。
 *
 * 外屏点击自动进入外屏直板竖屏工作台，内屏点击自动进入原厂内屏工作台；
 * 若当前已处于原子工作台内，再次点击直接退出工作台。
 * 全程零 system_server、零运行时 Root，通过签发不可伪造 PendingIntent 凭证通知 SystemUI 侧 Hook 执行。
 */
public final class WorkbenchTileService extends TileService {

    @Override
    public void onTileAdded() {
        super.onTileAdded();
        refreshTileState();
    }

    @Override
    public void onStartListening() {
        super.onStartListening();
        refreshTileState();
    }

    @Override
    public void onClick() {
        super.onClick();
        Runnable action = new Runnable() {
            @Override
            public void run() {
                dispatchToggleToSystemUi();
                collapseControlCenter();
            }
        };
        if (isLocked()) {
            unlockAndRun(action);
        } else {
            action.run();
        }
    }

    private void dispatchToggleToSystemUi() {
        try {
            PendingIntent token = PendingIntent.getBroadcast(
                    this,
                    0,
                    new Intent(WorkbenchTileContract.ACTION_TOGGLE_WORKBENCH).setPackage(getPackageName()),
                    PendingIntent.FLAG_IMMUTABLE);

            Intent broadcast = new Intent(WorkbenchTileContract.ACTION_TOGGLE_WORKBENCH);
            broadcast.setPackage(WorkbenchTileContract.PKG_SYSTEMUI);
            broadcast.putExtra(WorkbenchTileContract.EXTRA_CALLER_TOKEN, token);
            sendBroadcast(broadcast);
            Logx.i("Tile: sent toggle broadcast to SystemUI");
        } catch (Throwable t) {
            Logx.w("Tile: send toggle broadcast failed", t);
        }
    }

    /**
     * 使用官方 startActivityAndCollapse 收起 OriginOS 7 控制中心，
     * 落地到一个 0ms 即销毁的透明中转 Activity（不留最近任务记录、无视觉闪烁）。
     */
    @SuppressWarnings("deprecation")
    private void collapseControlCenter() {
        try {
            Intent trampoline = new Intent(this, TileCollapseActivity.class);
            trampoline.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_NO_ANIMATION
                    | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
            if (Build.VERSION.SDK_INT >= 34) {
                PendingIntent pi = PendingIntent.getActivity(
                        this,
                        1,
                        trampoline,
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                startActivityAndCollapse(pi);
            } else {
                startActivityAndCollapse(trampoline);
            }
        } catch (Throwable t) {
            Logx.w("Tile: startActivityAndCollapse failed (SystemUI fallback will collapse)", t);
        }
    }

    private void refreshTileState() {
        Tile tile = getQsTile();
        if (tile == null) {
            return;
        }
        boolean active = isWorkbenchActive();
        tile.setLabel("打开工作台");
        tile.setState(active ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        if (Build.VERSION.SDK_INT >= 29) {
            tile.setSubtitle(active ? "运行中 · 点击退出" : "内外屏自适应");
        }
        tile.updateTile();
    }

    private boolean isWorkbenchActive() {
        try {
            return Settings.System.getInt(
                    getContentResolver(), WorkbenchTileContract.SETTING_MULTI_TASK_MODE, 0) == 1;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
