package ru.ivanivorontsov.antipain

import android.app.Activity
import android.os.Bundle
import android.widget.Toast

/** Opens only an app previously registered in one of Anti-Pain's native clone profiles. */
class ContainerShortcutActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val userId = intent.getIntExtra(EXTRA_USER_ID, -1)
        val packageName = intent.getStringExtra(EXTRA_PACKAGE).orEmpty()
        try {
            ContainerManager.launch(this, userId, packageName)
        } catch (e: Exception) {
            Toast.makeText(
                this,
                e.message ?: getString(R.string.container_launch_failed),
                Toast.LENGTH_LONG,
            ).show()
        } finally {
            finish()
        }
    }

    companion object {
        const val EXTRA_USER_ID = "profile_user_id"
        const val EXTRA_PACKAGE = "profile_package"
    }
}
