package com.revela.capture

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent

/** Asks Android for nothing but this: an app with this role can't be removed, stopped or emptied. */
class BlockAdmin : DeviceAdminReceiver() {

    companion object {
        private fun name(context: Context) = ComponentName(context, BlockAdmin::class.java)

        private fun manager(context: Context) = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager

        fun isOn(context: Context): Boolean = manager(context).isAdminActive(name(context))

        /** Android's own page, on which the owner decides. */
        fun ask(context: Context): Intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
            .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, name(context))
            .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, context.getString(R.string.block_admin_explanation))

        fun turnOff(context: Context) {
            if (isOn(context)) manager(context).removeActiveAdmin(name(context))
        }
    }
}
