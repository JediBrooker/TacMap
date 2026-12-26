package com.tacmap.models

import android.Manifest
import android.app.Instrumentation
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelFileDescriptor
import org.junit.Assert.assertEquals

/** Grant only what each recording test needs, even on a fresh CI install. */
internal fun Instrumentation.grantRecordingPermissions(notifications: Boolean = false) {
    val permissions = buildList {
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (notifications && Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }
    for (permission in permissions) {
        if (targetContext.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) continue
        // UiAutomation.grantRuntimePermission requires API 28. Drain the pipe so API 26
        // also waits for the grant before the activity can open a permission dialog.
        val result = uiAutomation.executeShellCommand("pm grant ${targetContext.packageName} $permission")
        ParcelFileDescriptor.AutoCloseInputStream(result).use { it.readBytes() }
        assertEquals(permission, PackageManager.PERMISSION_GRANTED, targetContext.checkSelfPermission(permission))
    }
}
