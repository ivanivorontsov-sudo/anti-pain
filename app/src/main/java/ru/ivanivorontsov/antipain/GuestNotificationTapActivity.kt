package ru.ivanivorontsov.antipain

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import top.niunaijun.blackbox.BlackBoxCore

/**
 * Opens the guest app inside its virtual space when the user taps a proxied
 * notification that had no content intent of its own. Only the package name and
 * the space id are passed, never a nested Intent.
 */
class GuestNotificationTapActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent?.getStringExtra(EXTRA_PACKAGE)
        val userId = intent?.getIntExtra(EXTRA_USER, 0) ?: 0
        if (!pkg.isNullOrBlank()) {
            val launched = runCatching { BlackBoxCore.get().launchApk(pkg, userId) }.getOrDefault(false)
            if (!launched) {
                runCatching {
                    startActivity(
                        android.content.Intent(this, ContainerActivity::class.java)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
                Toast.makeText(this, R.string.container_launch_failed, Toast.LENGTH_SHORT).show()
            }
        }
        finish()
    }

    companion object {
        const val EXTRA_PACKAGE = "ru.ivanivorontsov.antipain.extra.GUEST_PACKAGE"
        const val EXTRA_USER = "ru.ivanivorontsov.antipain.extra.GUEST_USER"
    }
}
