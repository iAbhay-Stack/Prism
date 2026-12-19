package dev.prism

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class OfflinePermissionsTest {
    @Test
    fun offlineFileManagerPermissions() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val permissions =
            context.packageManager
                .getPackageInfo(
                    context.packageName,
                    android.content.pm.PackageManager.GET_PERMISSIONS,
                )
                .requestedPermissions
                .orEmpty()
        assertFalse(permissions.contains("android.permission.INTERNET"))
        assertTrue(permissions.contains("android.permission.MANAGE_EXTERNAL_STORAGE"))
    }
}
