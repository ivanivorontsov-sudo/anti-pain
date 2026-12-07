package ru.ivanivorontsov.antipain

import android.content.Intent
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

/** Real Android clone profiles, not rewritten APKs: apps keep their original package and signature. */
class ContainerActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var spacesHost: LinearLayout
    private lateinit var openShizukuButton: MaterialButton
    private lateinit var wirelessDebugButton: MaterialButton
    private lateinit var permissionButton: MaterialButton
    private lateinit var createSpaceButton: MaterialButton
    private lateinit var addPendingButton: MaterialButton

    private var pendingPackage: String? = null
    private var refreshing = false

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, _ ->
        if (requestCode == ContainerManager.PERMISSION_REQUEST_CODE) refreshScreen()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingPackage = intent.getStringExtra(EXTRA_ADD_PACKAGE)
        buildScreen()
        runCatching { Shizuku.addRequestPermissionResultListener(permissionListener) }
        refreshScreen()
    }

    override fun onResume() {
        super.onResume()
        refreshScreen()
    }

    override fun onDestroy() {
        runCatching { Shizuku.removeRequestPermissionResultListener(permissionListener) }
        super.onDestroy()
    }

    private fun buildScreen() {
        val scroll = ScrollView(this).apply {
            setBackgroundResource(R.drawable.bg_wave)
            clipToPadding = false
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(28))
        }

        column.addView(TextView(this).apply {
            setTextAppearance(R.style.Text_AntiPainClone_BrandTitle)
            text = getString(R.string.container_title)
        })
        column.addView(TextView(this).apply {
            setTextAppearance(R.style.Text_AntiPainClone_Detail)
            text = getString(R.string.container_intro)
            setPadding(0, dp(8), 0, dp(12))
        })

        statusText = TextView(this).apply {
            setTextAppearance(R.style.Text_AntiPainClone_Body)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundResource(R.drawable.bg_card)
        }
        column.addView(statusText, matchWidth())

        openShizukuButton = actionButton(R.string.container_open_shizuku)
        wirelessDebugButton = actionButton(R.string.container_wireless_debug)
        permissionButton = actionButton(R.string.container_grant_permission)
        createSpaceButton = actionButton(R.string.container_create_space)
        addPendingButton = actionButton(R.string.container_add_selected)

        column.addView(openShizukuButton, matchWidth(top = 10))
        column.addView(wirelessDebugButton, matchWidth(top = 8))
        column.addView(permissionButton, matchWidth(top = 8))
        column.addView(createSpaceButton, matchWidth(top = 14))
        column.addView(addPendingButton, matchWidth(top = 8))

        column.addView(TextView(this).apply {
            setTextAppearance(R.style.Text_AntiPainClone_Caption)
            text = getString(R.string.container_native_hint)
            setPadding(0, dp(14), 0, dp(14))
        })

        spacesHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        column.addView(spacesHost, matchWidth())

        column.addView(actionButton(R.string.action_close).apply {
            setOnClickListener { finish() }
        }, matchWidth(top = 18))

        scroll.addView(column)
        setContentView(scroll)

        openShizukuButton.setOnClickListener { openShizuku() }
        wirelessDebugButton.setOnClickListener { openWirelessDebugging() }
        permissionButton.setOnClickListener { requestPermission() }
        createSpaceButton.setOnClickListener { askCreateSpace() }
        addPendingButton.setOnClickListener { addPendingApp() }
    }

    private fun actionButton(label: Int): MaterialButton =
        MaterialButton(this).apply {
            setText(label)
            isAllCaps = false
            minHeight = dp(48)
        }

    private fun matchWidth(top: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            if (top > 0) topMargin = dp(top)
        }

    private fun refreshScreen() {
        if (refreshing || isFinishing || isDestroyed) return
        refreshing = true

        val running = ContainerManager.shizukuRunning()
        val allowed = ContainerManager.hasShizukuPermission()
        statusText.text = when {
            !running -> getString(R.string.container_status_stopped)
            !allowed -> getString(R.string.container_status_permission)
            else -> getString(R.string.container_status_ready)
        }

        openShizukuButton.visibility = if (running) View.GONE else View.VISIBLE
        wirelessDebugButton.visibility = if (running) View.GONE else View.VISIBLE
        permissionButton.visibility = if (running && !allowed) View.VISIBLE else View.GONE
        createSpaceButton.isEnabled = allowed
        createSpaceButton.alpha = if (allowed) 1f else 0.5f
        addPendingButton.visibility = if (pendingPackage.isNullOrBlank()) View.GONE else View.VISIBLE
        addPendingButton.isEnabled = allowed
        addPendingButton.alpha = if (allowed) 1f else 0.5f

        lifecycleScope.launch {
            val spaces = withContext(Dispatchers.IO) {
                ContainerManager.all(this@ContainerActivity).map { space ->
                    val apps = runCatching {
                        ContainerManager.apps(this@ContainerActivity, space)
                    }.getOrDefault(emptyList())
                    space to apps
                }
            }
            if (isFinishing || isDestroyed) return@launch
            renderSpaces(spaces)
            refreshing = false
        }
    }

    private fun renderSpaces(spaces: List<Pair<NativeCloneSpace, List<NativeCloneApp>>>) {
        spacesHost.removeAllViews()
        if (spaces.isEmpty()) {
            spacesHost.addView(TextView(this).apply {
                setTextAppearance(R.style.Text_AntiPainClone_Detail)
                text = getString(R.string.container_empty)
                setPadding(0, dp(12), 0, dp(12))
            })
            return
        }

        spaces.forEach { (space, apps) ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(14))
                setBackgroundResource(R.drawable.bg_card)
            }
            card.addView(TextView(this).apply {
                setTextAppearance(R.style.Text_AntiPainClone_SectionTitle)
                text = space.name
            })

            val controls = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            controls.addView(actionButton(R.string.container_add_apps).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                    marginEnd = dp(8)
                }
                setOnClickListener { chooseApps(space) }
                isEnabled = ContainerManager.hasShizukuPermission()
            })
            controls.addView(actionButton(R.string.container_delete_space).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
                setOnClickListener { confirmDeleteSpace(space) }
                isEnabled = ContainerManager.hasShizukuPermission()
            })
            card.addView(controls, matchWidth(top = 8))

            if (apps.isEmpty()) {
                card.addView(TextView(this).apply {
                    setTextAppearance(R.style.Text_AntiPainClone_Caption)
                    text = getString(R.string.container_no_apps)
                    setPadding(0, dp(10), 0, dp(4))
                })
            } else {
                apps.forEach { app -> card.addView(appRow(space, app), matchWidth(top = 8)) }
            }

            spacesHost.addView(card, matchWidth(top = 12))
        }
    }

    private fun appRow(space: NativeCloneSpace, app: NativeCloneApp): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        row.addView(ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = app.label
            setImageDrawable(runCatching { packageManager.getApplicationIcon(app.packageName) }.getOrNull())
        })

        row.addView(TextView(this).apply {
            setTextAppearance(R.style.Text_AntiPainClone_ItemTitle)
            text = app.label
            maxLines = 2
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
                marginEnd = dp(6)
            }
        })

        row.addView(smallAction(R.string.container_launch).apply {
            setOnClickListener {
                runCatching {
                    ContainerManager.launch(this@ContainerActivity, space.userId, app.packageName)
                }.onFailure { toast(it.message ?: getString(R.string.container_launch_failed)) }
            }
        })
        row.addView(smallAction(R.string.container_pin).apply {
            setOnClickListener { pinHomeShortcut(space, app) }
        })
        row.addView(smallAction(R.string.container_remove).apply {
            setOnClickListener { confirmRemoveApp(space, app) }
        })
        return row
    }

    private fun smallAction(label: Int): MaterialButton =
        MaterialButton(this).apply {
            setText(label)
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(6), 0, dp(6), 0)
            textSize = 11f
            minHeight = dp(40)
        }

    private fun chooseApps(space: NativeCloneSpace) {
        lifecycleScope.launch {
            val available = withContext(Dispatchers.IO) {
                AppRepository(this@ContainerActivity).listInstalledApps()
                    .filter { it.packageName !in space.packages && it.packageName != packageName }
                    .sortedBy { it.lowerLabel }
            }
            if (available.isEmpty()) {
                toast(getString(R.string.container_no_available_apps))
                return@launch
            }
            val selected = BooleanArray(available.size)
            val labels = available.map { it.label + "\\n" + it.packageName }.toTypedArray()
            MaterialAlertDialogBuilder(this@ContainerActivity)
                .setTitle(R.string.container_choose_apps)
                .setMultiChoiceItems(labels, selected) { _, which, checked -> selected[which] = checked }
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.container_add_apps) { _, _ ->
                    val packages = available.indices.filter { selected[it] }.map { available[it].packageName }
                    if (packages.isNotEmpty()) addAppsToSpace(space, packages)
                }
                .show()
        }
    }

    private fun addAppsToSpace(space: NativeCloneSpace, packages: List<String>) {
        lifecycleScope.launch {
            var added = 0
            var lastError: String? = null
            for (packageName in packages) {
                try {
                    ContainerManager.add(this@ContainerActivity, space, packageName)
                    added++
                } catch (e: Exception) {
                    lastError = e.message ?: e.javaClass.simpleName
                }
            }
            toast(
                if (added == packages.size) getString(R.string.container_added, added)
                else getString(R.string.container_added_partial, added, lastError ?: "ошибка"),
            )
            refreshScreen()
        }
    }

    private fun askCreateSpace() {
        if (!ContainerManager.hasShizukuPermission()) {
            requestPermission()
            return
        }
        val edit = EditText(this).apply {
            hint = getString(R.string.container_space_name_hint)
            setSingleLine(true)
            setText(getString(R.string.container_space_default_name, ContainerManager.all(this@ContainerActivity).size + 1))
            setSelection(text.length)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.container_create_space_title)
            .setMessage(R.string.container_create_space_body)
            .setView(edit)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.container_create_space) { _, _ ->
                lifecycleScope.launch {
                    try {
                        val space = ContainerManager.create(this@ContainerActivity, edit.text.toString())
                        toast(getString(R.string.container_space_created, space.name))
                        refreshScreen()
                        pendingPackage?.let { addPendingAppToSpace(space, it) }
                    } catch (e: Exception) {
                        showCreateError(e.message ?: e.javaClass.simpleName)
                    }
                }
            }
            .show()
    }

    private fun addPendingApp() {
        val packageName = pendingPackage ?: return
        val spaces = ContainerManager.all(this)
        if (spaces.isEmpty()) {
            askCreateSpace()
        } else if (spaces.size == 1) {
            addPendingAppToSpace(spaces.first(), packageName)
        } else {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.container_choose_space)
                .setItems(spaces.map { it.name }.toTypedArray()) { _, which ->
                    addPendingAppToSpace(spaces[which], packageName)
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
    }

    private fun addPendingAppToSpace(space: NativeCloneSpace, packageName: String) {
        lifecycleScope.launch {
            try {
                ContainerManager.add(this@ContainerActivity, space, packageName)
                toast(getString(R.string.container_added_app))
                pendingPackage = null
                addPendingButton.visibility = View.GONE
                refreshScreen()
            } catch (e: Exception) {
                showCreateError(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private fun confirmRemoveApp(space: NativeCloneSpace, app: NativeCloneApp) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.container_remove_app_title)
            .setMessage(getString(R.string.container_remove_app_body, app.label))
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.container_remove) { _, _ ->
                lifecycleScope.launch {
                    try {
                        ContainerManager.remove(this@ContainerActivity, space, app.packageName)
                        toast(getString(R.string.container_app_removed))
                        refreshScreen()
                    } catch (e: Exception) {
                        showCreateError(e.message ?: e.javaClass.simpleName)
                    }
                }
            }
            .show()
    }

    private fun confirmDeleteSpace(space: NativeCloneSpace) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.container_delete_space_title)
            .setMessage(getString(R.string.container_delete_space_body, space.name))
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.container_delete_space) { _, _ ->
                lifecycleScope.launch {
                    try {
                        ContainerManager.delete(this@ContainerActivity, space)
                        toast(getString(R.string.container_space_deleted))
                        refreshScreen()
                    } catch (e: Exception) {
                        showCreateError(e.message ?: e.javaClass.simpleName)
                    }
                }
            }
            .show()
    }

    private fun pinHomeShortcut(space: NativeCloneSpace, app: NativeCloneApp) {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(this)) {
            toast(getString(R.string.container_shortcuts_unsupported))
            return
        }
        try {
            val drawable: Drawable = packageManager.getApplicationIcon(app.packageName)
            val bitmap = drawable.toBitmap(dp(128), dp(128))
            val intent = Intent(this, ContainerShortcutActivity::class.java)
                .setAction(ACTION_LAUNCH_CONTAINER_APP)
                .putExtra(ContainerShortcutActivity.EXTRA_USER_ID, space.userId)
                .putExtra(ContainerShortcutActivity.EXTRA_PACKAGE, app.packageName)
            val shortcut = ShortcutInfoCompat.Builder(this, "space_" + space.userId + "_" + app.packageName)
                .setShortLabel(app.label.take(24))
                .setLongLabel(app.label + " · " + space.name)
                .setIcon(IconCompat.createWithBitmap(bitmap))
                .setIntent(intent)
                .build()
            val accepted = ShortcutManagerCompat.requestPinShortcut(this, shortcut, null)
            if (!accepted) toast(getString(R.string.container_shortcut_request_failed))
        } catch (e: Exception) {
            toast(getString(R.string.container_shortcut_request_failed) + " " + (e.message ?: ""))
        }
    }

    private fun requestPermission() {
        if (!ContainerManager.shizukuRunning()) openShizuku()
        else ContainerManager.requestShizukuPermission()
    }

    private fun openShizuku() {
        val launch = packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
        try {
            if (launch != null) startActivity(launch)
            else startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SHIZUKU_DOWNLOAD_URL)))
        } catch (_: Exception) {
            toast(getString(R.string.container_open_shizuku_failed))
        }
    }

    private fun openWirelessDebugging() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun showCreateError(message: String) {
        if (isFinishing || isDestroyed) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.container_profile_error_title)
            .setMessage(getString(R.string.container_profile_error_body, message))
            .setPositiveButton(R.string.action_close, null)
            .show()
    }

    private fun toast(message: String) {
        if (isFinishing || isDestroyed) return
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_ADD_PACKAGE = "container_add_package"
        const val ACTION_LAUNCH_CONTAINER_APP = "ru.ivanivorontsov.antipain.action.LAUNCH_PROFILE_APP"
        private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        private const val SHIZUKU_DOWNLOAD_URL = "https://shizuku.rikka.app/download/"
    }
}
