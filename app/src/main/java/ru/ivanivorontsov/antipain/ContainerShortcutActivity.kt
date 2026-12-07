package ru.ivanivorontsov.antipain

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import top.niunaijun.blackbox.BlackBoxCore

/** Launcher entry point for one pinned virtual-app instance. */
class ContainerShortcutActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val userId = intent.getIntExtra(EXTRA_USER_ID, -1)
        val packageName = intent.getStringExtra(EXTRA_PACKAGE).orEmpty()

        try {
            check(userId >= 0 && packageName.isNotBlank()) {
                getString(R.string.container_launch_failed)
            }
            val launched = BlackBoxCore.get().launchApk(packageName, userId)
            if (!launched) {
                Toast.makeText(
                    this,
                    getString(R.string.container_launch_failed),
                    Toast.LENGTH_LONG,
                ).show()
            }
        } catch (error: Exception) {
            Toast.makeText(
                this,
                error.message ?: getString(R.string.container_launch_failed),
                Toast.LENGTH_LONG,
            ).show()
        } finally {
            finish()
        }
    }

    companion object {
        const val EXTRA_USER_ID = "virtual_user_id"
        const val EXTRA_PACKAGE = "virtual_package"
    }
}
