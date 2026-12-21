package com.marios.swipephotocleaner.data;

import android.os.Environment;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowEnvironment;

/** Test-only implementation of the Android 30+ special grant query.
 * Robolectric 4.18 does not model this API; its real fallback expects a
 * mounted primary StorageVolume, absent in these synthetic provider tests.
 * Native tests still exercise the actual Android AppOp and process lifecycle.
 */
@Implements(Environment.class)
public class StorageManagerPermissionShadow extends ShadowEnvironment {
    public static volatile boolean managerGranted;

    @Implementation(minSdk = 30)
    protected static boolean isExternalStorageManager() {
        return managerGranted;
    }
}
