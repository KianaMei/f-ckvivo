package g;

import android.os.Bundle;

public class a0 {
    public static Bundle oom;

    public static boolean q(String policy, Bundle bundle) {
        if ("oom_common_override".equals(policy)) oom = new Bundle(bundle);
        return true;
    }
}
