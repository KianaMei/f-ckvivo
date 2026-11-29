package dev.ganvivo.vivoworkbench;

import android.app.Activity;
import android.os.Bundle;

/**
 * 极简透明中转页：仅用于配合 TileService.startActivityAndCollapse(PendingIntent)
 * 可靠收起 OriginOS 7 控制中心，创建瞬间即退出，不留任何最近任务记录。
 */
public final class TileCollapseActivity extends Activity {

    @Override
    @SuppressWarnings("deprecation")
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        finish();
        overridePendingTransition(0, 0);
    }
}
