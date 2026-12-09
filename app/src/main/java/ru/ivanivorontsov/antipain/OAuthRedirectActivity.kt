package ru.ivanivorontsov.antipain

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import top.niunaijun.blackbox.BlackBoxCore

class OAuthRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        forward(intent)
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        forward(intent)
        finish()
    }

    private fun forward(source: Intent?) {
        val data = source?.data ?: return
        val delivered = runCatching {
            val core = BlackBoxCore.get()
            val profiles = core.getUsers().map { it.id }.filter { it >= 0 }.distinct().sorted().ifEmpty { listOf(0) }
            val target = Intent(Intent.ACTION_VIEW, data)
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .addCategory(Intent.CATEGORY_DEFAULT)
            for (profile in profiles) {
                val resolved = BlackBoxCore.getBPackageManager().resolveActivity(target, 0, null, profile)
                    ?.activityInfo ?: continue
                val launch = Intent(target)
                    .setClassName(resolved.packageName, resolved.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                core.startActivity(launch, profile)
                return@runCatching true
            }
            false
        }.getOrDefault(false)
        if (!delivered) {
            Toast.makeText(this, R.string.oauth_redirect_missing, Toast.LENGTH_LONG).show()
        }
    }
}
