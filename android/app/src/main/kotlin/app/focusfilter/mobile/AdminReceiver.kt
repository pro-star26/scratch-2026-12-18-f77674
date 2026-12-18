package app.focusfilter.mobile

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * Makes the app a device administrator, which asks for no powers. While it is active Android refuses to uninstall
 * the app (including with `adb uninstall`) until the administrator is deactivated in Settings. That Settings page
 * is guarded by Protection like the other pages that remove the app.
 */
class AdminReceiver : DeviceAdminReceiver() {
    override fun onDisableRequested(context: Context, intent: Intent): CharSequence =
        "Focus Filter Suite is protecting your settings. Deactivating it makes the app removable."

    companion object {
        fun component(ctx: Context) = ComponentName(ctx.applicationContext, AdminReceiver::class.java)

        fun isActive(ctx: Context): Boolean = try {
            (ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager).isAdminActive(component(ctx))
        } catch (e: Exception) { false }

        fun activateIntent(ctx: Context): Intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
            .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, component(ctx))
            .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                "Stops the app being uninstalled (including from a computer) until you deactivate this in Settings. It asks for no other permissions.")
    }
}
