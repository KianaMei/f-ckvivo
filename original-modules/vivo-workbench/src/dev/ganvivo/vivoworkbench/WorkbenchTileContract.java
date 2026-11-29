package dev.ganvivo.vivoworkbench;

/**
 * 控制中心磁贴与 SystemUI Hook 侧的内部通信契约。
 */
final class WorkbenchTileContract {

    static final String PKG_SELF = "dev.ganvivo.vivoworkbench";
    static final String PKG_SYSTEMUI = "com.android.systemui";

    /** 通知 SystemUI 切换（进入/退出）原子工作台的显式广播 Action。 */
    static final String ACTION_TOGGLE_WORKBENCH = "dev.ganvivo.vivoworkbench.action.TOGGLE_WORKBENCH";

    /** 由本模块签发的不可伪造 PendingIntent 凭证（SystemUI 侧校验 creatorPackage）。 */
    static final String EXTRA_CALLER_TOKEN = "caller_token";

    /** OriginOS 7 原子工作台激活态写入的 Settings.System 键（1=运行中，0=未运行）。 */
    static final String SETTING_MULTI_TASK_MODE = "vivo_multi_task_mode";

    private WorkbenchTileContract() {
    }
}
