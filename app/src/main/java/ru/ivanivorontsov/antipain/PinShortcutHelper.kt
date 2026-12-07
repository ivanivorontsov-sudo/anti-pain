package ru.ivanivorontsov.antipain

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat

/** Requests launcher confirmation for a home-screen shortcut to an installed clone. */
object PinShortcutHelper {
    enum class Result { REQUESTED, NOT_INSTALLED, NOT_SUPPORTED, FAILED }

    fun request(context: Context, packageName: String, label: String): Result {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) {
            return Result.NOT_SUPPORTED
        }
        val launchIntent = try {
            context.packageManager.getLaunchIntentForPackage(packageName)
        } catch (_: Exception) {
            null
        } ?: return Result.NOT_INSTALLED

        return try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val shortcut = ShortcutInfoCompat.Builder(context, "clone-$packageName")
                .setShortLabel(label.take(25).ifBlank { packageName })
                .setLongLabel(label.ifBlank { packageName })
                .setIntent(launchIntent)
                .apply {
                    runCatching {
                        val drawable = context.packageManager.getApplicationIcon(packageName)
                        val width = drawable.intrinsicWidth.coerceIn(1, 512)
                        val height = drawable.intrinsicHeight.coerceIn(1, 512)
                        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        drawable.setBounds(0, 0, width, height)
                        drawable.draw(Canvas(bitmap))
                        IconCompat.createWithBitmap(bitmap)
                    }.getOrNull()?.let { setIcon(it) }
                }
                .build()
            if (ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)) {
                Result.REQUESTED
            } else {
                Result.NOT_SUPPORTED
            }
        } catch (_: Exception) {
            Result.FAILED
        }
    }
}
