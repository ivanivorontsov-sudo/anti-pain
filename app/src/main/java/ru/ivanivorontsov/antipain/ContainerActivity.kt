package ru.ivanivorontsov.antipain

import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.widget.doAfterTextChanged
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
import top.niunaijun.blackbox.BlackBoxCore
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Apps run inside the embedded BlackBox virtual Android runtime.
 * One virtual user is one independent space with its own app data.
 */
class ContainerActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var profileBar: LinearLayout
    private lateinit var appsHost: LinearLayout
    private lateinit var addAppsButton: MaterialButton
    private lateinit var newSpaceButton: MaterialButton
    private lateinit var googleServicesButton: MaterialButton
    private lateinit var exportBackupButton: MaterialButton
    private lateinit var importBackupButton: MaterialButton

    private var pendingBackupPassword: CharArray? = null

    private val createBackupDocument =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            val password = pendingBackupPassword
            pendingBackupPassword = null
            if (uri == null) {
                password?.fill('\u0000')
            } else if (password != null) {
                exportProfileBackup(uri, password)
            }
        }

    private val openBackupDocument =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) askImportPassword { password -> readProfileBackup(uri, password) }
        }

    private var googleServicesSupportedOnDevice = false
    private var googleServicesInstalledInProfile = false
    private var activeProfile = 0
    private var profileIds: List<Int> = listOf(0)
    private var refreshing = false
    private var pendingPackage: String? = null
    private var pendingImportHandled = false

    private data class RestoreSummary(
        val createdSpaces: Int,
        val installedApps: Int,
        val alreadyInstalledApps: Int,
        val unavailableApps: Int,
        val failedApps: Int,
        val restoredGoogleSets: Int,
        val skippedGoogleSets: Int,
        val failedSpaces: Int,
    )

    private data class VirtualApp(
        val packageName: String,
        val label: String,
        val icon: Drawable?,
        val launchable: Boolean,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingPackage = intent.getStringExtra(EXTRA_ADD_PACKAGE)
        buildScreen()
        refreshScreen()
    }

    override fun onResume() {
        super.onResume()
        refreshScreen()
    }

    override fun onDestroy() {
        pendingBackupPassword?.fill('\u0000')
        pendingBackupPassword = null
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
        }, matchWidth())

        column.addView(TextView(this).apply {
            setTextAppearance(R.style.Text_AntiPainClone_Detail)
            text = getString(R.string.container_intro)
            setPadding(0, dp(8), 0, dp(14))
        }, matchWidth())

        statusText = TextView(this).apply {
            setTextAppearance(R.style.Text_AntiPainClone_Body)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundResource(R.drawable.bg_card)
        }
        column.addView(statusText, matchWidth())

        column.addView(TextView(this).apply {
            setTextAppearance(R.style.Text_AntiPainClone_SectionTitle)
            text = getString(R.string.container_spaces_heading)
            setPadding(0, dp(18), 0, dp(6))
        }, matchWidth())

        val profileScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
        }
        profileBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        profileScroll.addView(profileBar)
        column.addView(profileScroll, matchWidth())

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        addAppsButton = actionButton(R.string.container_add_apps).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(56), 1f).apply {
                marginEnd = dp(8)
            }
            setOnClickListener { chooseApps() }
        }
        newSpaceButton = actionButton(R.string.container_create_space).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(56), 1f)
            setOnClickListener { createSpace() }
        }
        actions.addView(addAppsButton)
        actions.addView(newSpaceButton)
        column.addView(actions, matchWidth(top = 12))

        val backupActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        exportBackupButton = actionButton(R.string.container_backup_export).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                marginEnd = dp(6)
            }
            isEnabled = false
            setOnClickListener { askExportPassword() }
        }
        importBackupButton = actionButton(R.string.container_backup_import).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                marginStart = dp(6)
            }
            isEnabled = false
            setOnClickListener {
                openBackupDocument.launch(arrayOf("application/octet-stream", "*/*"))
            }
        }
        backupActions.addView(exportBackupButton)
        backupActions.addView(importBackupButton)
        column.addView(backupActions, matchWidth(top = 8))
        column.addView(TextView(this).apply {
            setTextAppearance(R.style.Text_AntiPainClone_Caption)
            text = getString(R.string.container_backup_hint)
            setPadding(0, dp(4), 0, dp(4))
        }, matchWidth())

        googleServicesButton = actionButton(R.string.container_google_services).apply {
            setOnClickListener { connectGoogleServices() }
        }
        column.addView(googleServicesButton, matchWidth(top = 8))

        column.addView(TextView(this).apply {
            setTextAppearance(R.style.Text_AntiPainClone_Caption)
            text = getString(R.string.container_native_hint)
            setPadding(0, dp(12), 0, dp(12))
        }, matchWidth())

        appsHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        column.addView(appsHost, matchWidth())

        column.addView(actionButton(R.string.action_close).apply {
            setOnClickListener { finish() }
        }, matchWidth(top = 18))

        scroll.addView(column)
        setContentView(scroll)
    }

    private fun refreshScreen() {
        if (refreshing || isFinishing || isDestroyed) return
        refreshing = true
        statusText.text = getString(R.string.container_status_loading)
        addAppsButton.isEnabled = false
        newSpaceButton.isEnabled = false

        lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    check(EngineRuntime.initializationError == null) {
                        getString(
                            R.string.container_engine_error,
                            EngineRuntime.initializationError.orEmpty(),
                        )
                    }
                    val core = BlackBoxCore.get()
                    core.ensureBlackProcessInitialized()

                    var ids = core.getUsers().map { it.id }.filter { it >= 0 }.distinct().sorted()
                    if (0 !in ids) {
                        core.createUser(0)
                        ids = core.getUsers().map { it.id }.filter { it >= 0 }.distinct().sorted()
                    }
                    if (ids.isEmpty()) ids = listOf(0)
                    val selected = if (activeProfile in ids) activeProfile else ids.first()
                    val hostApps = AppRepository(this@ContainerActivity).listInstalledApps()
                    val originalApps = hostApps.associateBy { it.packageName }
                    val installed = core.getInstalledApplications(0, selected).orEmpty()
                    val googleServicesSupported = core.isSupportGms()
                    val googleServicesInstalled = core.isInstallGms(selected)
                    val apps = installed.map { info ->
                        val original = originalApps[info.packageName]
                        val label = original?.label ?: runCatching {
                            info.loadLabel(packageManager).toString()
                        }.getOrDefault(info.packageName)
                        val icon = AppIcons.load(
                            this@ContainerActivity,
                            info.packageName,
                            dp(48),
                        ) ?: runCatching { info.loadIcon(packageManager) }.getOrNull()
                        val launchable = runCatching {
                            BlackBoxCore.getBPackageManager()
                                .getLaunchIntentForPackage(info.packageName, selected) != null
                        }.getOrDefault(false)
                        VirtualApp(info.packageName, label, icon, launchable)
                    }.sortedBy { it.label.lowercase() }
                    ScreenState(
                        profileIds = ids,
                        selectedProfile = selected,
                        apps = apps,
                        googleServicesSupported = googleServicesSupported,
                        googleServicesInstalled = googleServicesInstalled,
                    )
                }
            }

            if (isFinishing || isDestroyed) {
                refreshing = false
                return@launch
            }

            result.onSuccess { state ->
                profileIds = state.profileIds
                activeProfile = state.selectedProfile
                statusText.text = getString(R.string.container_status_ready)
                addAppsButton.isEnabled = true
                newSpaceButton.isEnabled = true
                exportBackupButton.isEnabled = true
                importBackupButton.isEnabled = true
                googleServicesSupportedOnDevice = state.googleServicesSupported
                googleServicesInstalledInProfile = state.googleServicesInstalled
                googleServicesButton.visibility = View.VISIBLE
                googleServicesButton.isEnabled = state.googleServicesSupported
                googleServicesButton.text = getString(
                    when {
                        !state.googleServicesSupported -> R.string.container_google_services_missing
                        state.googleServicesInstalled -> R.string.container_google_services_repair
                        else -> R.string.container_google_services
                    },
                )
                renderProfiles()
                renderApps(state.apps)
                importPendingPackageIfNeeded()
            }.onFailure { error ->
                statusText.text = getString(
                    R.string.container_status_failed,
                    error.message ?: error.javaClass.simpleName,
                )
                profileBar.removeAllViews()
                appsHost.removeAllViews()
                addAppsButton.isEnabled = false
                newSpaceButton.isEnabled = false
                exportBackupButton.isEnabled = false
                importBackupButton.isEnabled = false
                googleServicesButton.visibility = View.VISIBLE
                googleServicesButton.isEnabled = false
                googleServicesButton.setText(R.string.container_google_services_missing)
            }
            refreshing = false
        }
    }

    private data class ScreenState(
        val profileIds: List<Int>,
        val selectedProfile: Int,
        val apps: List<VirtualApp>,
        val googleServicesSupported: Boolean,
        val googleServicesInstalled: Boolean,
    )

    private fun askExportPassword() {
        val passwordInput = EditText(this).apply {
            hint = getString(R.string.container_backup_password_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(ProfileBackupCodec.MAX_PASSWORD_LENGTH))
            setSingleLine(true)
        }
        val confirmInput = EditText(this).apply {
            hint = getString(R.string.container_backup_password_confirm)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(ProfileBackupCodec.MAX_PASSWORD_LENGTH))
            setSingleLine(true)
        }
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), 0)
            addView(passwordInput, matchWidth())
            addView(confirmInput, matchWidth(top = 8))
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.container_backup_export_title)
            .setMessage(R.string.container_backup_password_help)
            .setView(fields)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_continue, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = passwordInput.text?.toString().orEmpty()
                when {
                    value.length < ProfileBackupCodec.MIN_PASSWORD_LENGTH ->
                        toast(getString(R.string.container_backup_password_short))
                    value != confirmInput.text?.toString().orEmpty() ->
                        toast(getString(R.string.container_backup_password_mismatch))
                    else -> {
                        pendingBackupPassword = value.toCharArray()
                        passwordInput.text?.clear()
                        confirmInput.text?.clear()
                        dialog.dismiss()
                        createBackupDocument.launch("virtual-spaces.apbackup")
                    }
                }
            }
        }
        dialog.show()
    }

    private fun askImportPassword(onPassword: (CharArray) -> Unit) {
        val passwordInput = EditText(this).apply {
            hint = getString(R.string.container_backup_password_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(ProfileBackupCodec.MAX_PASSWORD_LENGTH))
            setSingleLine(true)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.container_backup_import_title)
            .setMessage(R.string.container_backup_import_help)
            .setView(passwordInput)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_continue, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = passwordInput.text?.toString().orEmpty()
                if (value.length < ProfileBackupCodec.MIN_PASSWORD_LENGTH) {
                    toast(getString(R.string.container_backup_password_short))
                } else {
                    val password = value.toCharArray()
                    passwordInput.text?.clear()
                    dialog.dismiss()
                    onPassword(password)
                }
            }
        }
        dialog.show()
    }

    private fun exportProfileBackup(uri: android.net.Uri, password: CharArray) {
        lifecycleScope.launch {
            val error = try {
                withContext(Dispatchers.IO) {
                    runCatching {
                        val core = BlackBoxCore.get()
                        val ids = core.getUsers()
                            .map { it.id }
                            .filter { it >= 0 }
                            .distinct()
                            .sorted()
                            .ifEmpty { listOf(0) }
                        val profiles = ids.map { id ->
                            val packages = core.getInstalledApplications(0, id)
                                .orEmpty()
                                .mapNotNull { it.packageName }
                                .filter { it != packageName }
                                .distinct()
                                .sorted()
                            VirtualProfileBackup(
                                sourceProfileId = id,
                                name = if (id == 0) {
                                    getString(R.string.container_main_space)
                                } else {
                                    getString(R.string.container_space_number, id + 1)
                                },
                                packages = packages,
                                googleServicesInstalled = runCatching {
                                    core.isInstallGms(id)
                                }.getOrDefault(false),
                            )
                        }
                        val bytes = ProfileBackupCodec.encode(profiles, password)
                        try {
                            val output = contentResolver.openOutputStream(uri, "wt")
                                ?: throw IllegalStateException("BACKUP_OUTPUT_UNAVAILABLE")
                            output.use { it.write(bytes) }
                        } finally {
                            bytes.fill(0)
                        }
                    }.exceptionOrNull()
                }
            } finally {
                password.fill('\u0000')
            }
            if (isFinishing || isDestroyed) return@launch
            if (error == null) {
                toast(getString(R.string.container_backup_export_success))
            } else {
                toast(getString(R.string.container_backup_export_failed))
            }
        }
    }

    private fun readProfileBackup(uri: android.net.Uri, password: CharArray) {
        lifecycleScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    runCatching {
                        val input = contentResolver.openInputStream(uri)
                            ?: throw IllegalStateException("BACKUP_INPUT_UNAVAILABLE")
                        val bytes = input.use { stream ->
                            val output = ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            var total = 0
                            while (true) {
                                val count = stream.read(buffer)
                                if (count < 0) break
                                total += count
                                require(total <= ProfileBackupCodec.MAX_FILE_SIZE_BYTES) {
                                    "BACKUP_TOO_LARGE"
                                }
                                output.write(buffer, 0, count)
                            }
                            output.toByteArray()
                        }
                        try {
                            val profiles = ProfileBackupCodec.decode(bytes, password)
                            val available = AppRepository(this@ContainerActivity)
                                .listInstalledApps()
                                .associateBy { it.packageName }
                            profiles to available
                        } finally {
                            bytes.fill(0)
                        }
                    }
                }
            } finally {
                password.fill('\u0000')
            }
            if (isFinishing || isDestroyed) return@launch
            result.onSuccess { (profiles, available) ->
                showRestorePreview(profiles, available)
            }.onFailure { error ->
                toast(
                    if (error.message == "WRONG_PASSWORD_OR_CORRUPT_BACKUP") {
                        getString(R.string.container_backup_invalid_password)
                    } else {
                        getString(R.string.container_backup_import_failed)
                    },
                )
            }
        }
    }

    private fun showRestorePreview(
        profiles: List<VirtualProfileBackup>,
        availableApps: Map<String, InstalledApp>,
    ) {
        val total = profiles.sumOf { it.packages.size }
        val available = profiles.sumOf { profile ->
            profile.packages.count { it in availableApps && it != packageName }
        }
        val missing = total - available
        val gmsProfiles = profiles.count { it.googleServicesInstalled }
        val details = profiles.sortedBy { it.sourceProfileId }.joinToString(separator = "\\n") { profile ->
            val title = if (profile.sourceProfileId == 0) {
                getString(R.string.container_main_space)
            } else {
                getString(R.string.container_space_number, profile.sourceProfileId + 1)
            }
            "• $title: ${profile.packages.size} приложений" +
                if (profile.googleServicesInstalled) " · GMS" else ""
        }
        val message = getString(
            R.string.container_backup_preview,
            profiles.size,
            total,
            available,
            missing,
            gmsProfiles,
        ) + "\\n\\n" + details

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.container_backup_preview_title)
            .setMessage(message)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.container_backup_restore_action) { _, _ ->
                restoreProfiles(profiles, availableApps)
            }
            .show()
    }

    private fun restoreProfiles(
        profiles: List<VirtualProfileBackup>,
        availableApps: Map<String, InstalledApp>,
    ) {
        exportBackupButton.isEnabled = false
        importBackupButton.isEnabled = false
        addAppsButton.isEnabled = false
        newSpaceButton.isEnabled = false
        toast(getString(R.string.container_backup_restore_started))
        lifecycleScope.launch {
            val summary = try {
                withContext(Dispatchers.IO) {
                    val core = BlackBoxCore.get()
                    val occupiedIds = core.getUsers()
                        .map { it.id }
                        .filter { it >= 0 }
                        .toMutableSet()
                    var createdSpaces = 0
                    var installedApps = 0
                    var alreadyInstalledApps = 0
                    var unavailableApps = 0
                    var failedApps = 0
                    var restoredGoogleSets = 0
                    var skippedGoogleSets = 0
                    var failedSpaces = 0

                    profiles.sortedBy { it.sourceProfileId }.forEach { profile ->
                        val targetId = if (profile.sourceProfileId == 0) {
                            0
                        } else {
                            val preferredId = profile.sourceProfileId
                            val targetId = if (preferredId > 0 && preferredId !in occupiedIds) {
                                preferredId
                            } else {
                                (occupiedIds.maxOrNull() ?: 0) + 1
                            }
                            val user = runCatching { core.createUser(targetId) }.getOrNull()
                            if (user == null || user.id < 0) {
                                failedSpaces++
                                failedApps += profile.packages.size
                                return@forEach
                            }
                            occupiedIds.add(user.id)
                            createdSpaces++
                            user.id
                        }

                        if (profile.googleServicesInstalled && !runCatching {
                                core.isInstallGms(targetId)
                            }.getOrDefault(false)
                        ) {
                            if (!runCatching { core.isSupportGms() }.getOrDefault(false)) {
                                skippedGoogleSets++
                            } else {
                                val gmsResult = runCatching {
                                    val result = core.installGms(targetId)
                                    check(result.success && core.isInstallGms(targetId)) {
                                        result.msg?.takeIf { it.isNotBlank() } ?: "GMS_INSTALL_FAILED"
                                    }
                                }
                                if (gmsResult.isSuccess) restoredGoogleSets++ else skippedGoogleSets++
                            }
                        }

                        for (pkg in profile.packages) {
                            if (pkg == packageName) {
                                unavailableApps++
                                continue
                            }
                            val app = availableApps[pkg]
                            if (app == null) {
                                unavailableApps++
                                continue
                            }
                            try {
                                if (core.isInstalled(pkg, targetId)) {
                                    alreadyInstalledApps++
                                    continue
                                }
                                val result = core.installPackageAsUser(File(app.sourceDir), targetId)
                                check(result.success && core.isInstalled(pkg, targetId)) {
                                    result.msg?.takeIf { it.isNotBlank() } ?: "APP_INSTALL_FAILED"
                                }
                                installedApps++
                            } catch (_: Exception) {
                                failedApps++
                            }
                        }
                    }

                    RestoreSummary(
                        createdSpaces,
                        installedApps,
                        alreadyInstalledApps,
                        unavailableApps,
                        failedApps,
                        restoredGoogleSets,
                        skippedGoogleSets,
                        failedSpaces,
                    )
                }
            } catch (error: Exception) {
                if (!isFinishing && !isDestroyed) {
                    showError(error.message ?: getString(R.string.container_backup_import_failed))
                    refreshScreen()
                }
                return@launch
            }

            if (isFinishing || isDestroyed) return@launch
            refreshScreen()
            MaterialAlertDialogBuilder(this@ContainerActivity)
                .setTitle(R.string.container_backup_restore_done_title)
                .setMessage(
                    getString(
                        R.string.container_backup_restore_done,
                        summary.createdSpaces,
                        summary.installedApps,
                        summary.alreadyInstalledApps,
                        summary.unavailableApps,
                        summary.failedApps,
                        summary.restoredGoogleSets,
                        summary.skippedGoogleSets,
                        summary.failedSpaces,
                    ),
                )
                .setPositiveButton(R.string.action_close, null)
                .show()
        }
    }

    private fun renderProfiles() {
        profileBar.removeAllViews()
        profileIds.forEach { id ->
            val selected = id == activeProfile
            val button = actionButton(R.string.container_main_space).apply {
                text = if (id == 0) {
                    getString(R.string.container_main_space)
                } else {
                    getString(R.string.container_space_number, id + 1)
                }
                isSelected = selected
                alpha = if (selected) 1f else 0.72f
                setOnClickListener {
                    if (activeProfile != id) {
                        activeProfile = id
                        refreshScreen()
                    }
                }
            }
            profileBar.addView(
                button,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(42),
                ).apply { marginEnd = dp(4) },
            )
            if (id != 0) {
                profileBar.addView(smallAction(R.string.container_delete_space).apply {
                    contentDescription = getString(
                        R.string.container_delete_space_body,
                        getString(R.string.container_space_number, id + 1),
                    )
                    setOnClickListener { confirmDeleteSpace(id) }
                }, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(42),
                ).apply { marginEnd = dp(8) })
            }
        }
    }

    private fun renderApps(apps: List<VirtualApp>) {
        appsHost.removeAllViews()
        if (apps.isEmpty()) {
            appsHost.addView(TextView(this).apply {
                setTextAppearance(R.style.Text_AntiPainClone_Detail)
                text = getString(R.string.container_no_apps)
                setPadding(0, dp(16), 0, dp(16))
            })
            return
        }
        apps.forEach { app ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(8), dp(6), dp(8))
                setBackgroundResource(R.drawable.bg_card_ripple)
                if (app.launchable) {
                    setOnClickListener { launchApp(app.packageName) }
                }
                isClickable = app.launchable
                isFocusable = app.launchable
            }
            row.addView(ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = app.label
                setImageDrawable(app.icon ?: packageManager.defaultActivityIcon)
            })

            row.addView(TextView(this).apply {
                setTextAppearance(R.style.Text_AntiPainClone_ItemTitle)
                text = app.label
                maxLines = 2
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(10)
                    marginEnd = dp(6)
                }
            })

            if (app.launchable) {
                row.addView(smallAction(R.string.container_launch).apply {
                    setOnClickListener { launchApp(app.packageName) }
                })
            } else {
                row.addView(TextView(this).apply {
                    setTextAppearance(R.style.Text_AntiPainClone_Caption)
                    text = getString(R.string.container_background_component)
                    setPadding(dp(6), 0, dp(6), 0)
                })
            }
            row.addView(smallAction(R.string.container_more).apply {
                setOnClickListener { showAppMenu(this, app) }
            })
            appsHost.addView(row, matchWidth(top = 8))
        }
    }

    private fun showAppMenu(anchor: View, app: VirtualApp) {
        PopupMenu(this, anchor).apply {
            if (app.launchable) {
                menu.add(0, MENU_PIN, 0, R.string.container_pin)
            }
            menu.add(0, MENU_REMOVE, 1, R.string.container_remove)
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    MENU_PIN -> {
                        pinHomeShortcut(app)
                        true
                    }
                    MENU_REMOVE -> {
                        confirmRemoveApp(app)
                        true
                    }
                    else -> false
                }
            }
            show()
        }
    }

    private fun importPendingPackageIfNeeded() {
        val requestedPackage = pendingPackage ?: return
        if (pendingImportHandled) return
        pendingImportHandled = true
        lifecycleScope.launch {
            val installed = runCatching {
                withContext(Dispatchers.IO) {
                    AppRepository(this@ContainerActivity).findInstalledApp(requestedPackage)
                }
            }.getOrNull()
            if (installed == null) {
                toast(getString(R.string.error_app_not_found))
                pendingPackage = null
                return@launch
            }
            if (runCatching {
                    withContext(Dispatchers.IO) {
                        BlackBoxCore.get().isInstalled(requestedPackage, activeProfile)
                    }
                }.getOrDefault(false)
            ) {
                toast(getString(R.string.container_already_added))
                pendingPackage = null
                return@launch
            }
            installApps(listOf(installed))
            pendingPackage = null
        }
    }

    private fun chooseApps() {
        lifecycleScope.launch {
            val available = runCatching {
                withContext(Dispatchers.IO) {
                    val core = BlackBoxCore.get()
                    val alreadyInstalled = core.getInstalledApplications(0, activeProfile)
                        .orEmpty().map { it.packageName }.toSet()
                    AppRepository(this@ContainerActivity).listInstalledApps()
                        .filter {
                            it.packageName !in alreadyInstalled &&
                                it.packageName != packageName
                        }
                        .sortedBy { it.lowerLabel }
                }
            }.getOrElse {
                toast(it.message ?: getString(R.string.container_no_available_apps))
                return@launch
            }

            if (available.isEmpty()) {
                toast(getString(R.string.container_no_available_apps))
                return@launch
            }

            val selectedPackages = linkedSetOf<String>()
            val content = LinearLayout(this@ContainerActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(8), dp(18), dp(8))
            }
            val search = EditText(this@ContainerActivity).apply {
                hint = getString(R.string.container_search_apps)
                inputType = InputType.TYPE_CLASS_TEXT
                setSingleLine(true)
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            }
            content.addView(search, matchWidth())

            val listView = ListView(this@ContainerActivity).apply {
                choiceMode = ListView.CHOICE_MODE_MULTIPLE
                dividerHeight = dp(1)
            }
            val adapter = object : ArrayAdapter<InstalledApp>(
                this@ContainerActivity,
                android.R.layout.simple_list_item_multiple_choice,
                available.toMutableList(),
            ) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val row = super.getView(position, convertView, parent) as TextView
                    val app = getItem(position) ?: return row
                    row.text = "${app.label}\\n${app.packageName}"
                    row.maxLines = 2
                    row.ellipsize = TextUtils.TruncateAt.END
                    row.textSize = 13f
                    row.setPadding(dp(12), dp(9), dp(12), dp(9))
                    return row
                }
            }
            listView.adapter = adapter
            content.addView(
                listView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(380),
                ),
            )

            val dialog = MaterialAlertDialogBuilder(this@ContainerActivity)
                .setTitle(R.string.container_choose_apps)
                .setView(content)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.container_add_apps, null)
                .create()

            listView.setOnItemClickListener { _, _, position, _ ->
                val app = adapter.getItem(position) ?: return@setOnItemClickListener
                if (listView.isItemChecked(position)) {
                    selectedPackages.add(app.packageName)
                } else {
                    selectedPackages.remove(app.packageName)
                }
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled =
                    selectedPackages.isNotEmpty()
            }

            search.doAfterTextChanged { editable ->
                val query = editable?.toString()?.trim().orEmpty()
                val filtered = available.filter {
                    query.isEmpty() ||
                        it.label.contains(query, ignoreCase = true) ||
                        it.packageName.contains(query, ignoreCase = true)
                }
                adapter.clear()
                adapter.addAll(filtered)
                listView.clearChoices()
                filtered.forEachIndexed { index, app ->
                    if (app.packageName in selectedPackages) {
                        listView.setItemChecked(index, true)
                    }
                }
            }

            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
                    isEnabled = selectedPackages.isNotEmpty()
                    setOnClickListener {
                        val chosen = available.filter { it.packageName in selectedPackages }
                        dialog.dismiss()
                        if (chosen.isNotEmpty()) installApps(chosen)
                    }
                }
            }
            dialog.show()
        }
    }

    private fun connectGoogleServices() {
        if (!googleServicesSupportedOnDevice) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.container_google_services_title)
                .setMessage(R.string.container_google_services_missing_body)
                .setPositiveButton(R.string.action_close, null)
                .show()
            return
        }

        val targetProfile = activeProfile
        val repairExisting = googleServicesInstalledInProfile
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.container_google_services_title)
            .setMessage(
                if (repairExisting) {
                    R.string.container_google_services_repair_confirm
                } else {
                    R.string.container_google_services_confirm
                },
            )
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(
                if (repairExisting) {
                    R.string.container_google_services_repair
                } else {
                    R.string.container_google_services_add
                },
            ) { _, _ ->
                lifecycleScope.launch {
                    googleServicesButton.isEnabled = false
                    val result = runCatching {
                        withContext(Dispatchers.IO) {
                            val core = BlackBoxCore.get()
                            if (repairExisting) {
                                check(core.uninstallGms(targetProfile)) {
                                    getString(R.string.container_google_services_remove_failed)
                                }
                            }
                            val install = core.installGms(targetProfile)
                            check(install.success) {
                                install.msg?.takeIf { it.isNotBlank() }
                                    ?: getString(R.string.container_google_services_install_failed)
                            }
                            check(core.isInstallGms(targetProfile)) {
                                getString(R.string.container_google_services_install_failed)
                            }
                        }
                    }
                    result.onSuccess {
                        toast(getString(R.string.container_google_services_done))
                        refreshScreen()
                    }.onFailure {
                        showError(it.message ?: getString(R.string.container_google_services_install_failed))
                        refreshScreen()
                    }
                }
            }
            .show()
    }

    private fun installApps(apps: List<InstalledApp>) {
        val targetProfile = activeProfile
        lifecycleScope.launch {
            addAppsButton.isEnabled = false
            var installedCount = 0
            val errors = mutableListOf<String>()

            for (app in apps) {
                val result = runCatching {
                    withContext(Dispatchers.IO) {
                        val core = BlackBoxCore.get()
                        val install = core.installPackageAsUser(File(app.sourceDir), targetProfile)
                        val isInstalled = core.isInstalled(app.packageName, targetProfile)
                        check(install.success && isInstalled) {
                            install.msg?.takeIf { it.isNotBlank() }
                                ?: getString(R.string.container_install_failed, app.label)
                        }
                    }
                }
                if (result.isSuccess) installedCount++
                else errors += "${app.label}: ${result.exceptionOrNull()?.message ?: "ошибка"}"
            }

            toast(
                if (errors.isEmpty()) {
                    getString(R.string.container_added, installedCount)
                } else {
                    getString(
                        R.string.container_added_partial,
                        installedCount,
                        errors.take(2).joinToString("; "),
                    )
                },
            )
            AppRepository.invalidate()
            addAppsButton.isEnabled = true
            refreshScreen()
        }
    }

    private fun confirmDeleteSpace(profileId: Int) {
        if (profileId == 0) return
        val name = getString(R.string.container_space_number, profileId + 1)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.container_delete_space_title)
            .setMessage(getString(R.string.container_delete_space_body, name))
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.container_delete_space) { _, _ ->
                lifecycleScope.launch {
                    val result = runCatching {
                        withContext(Dispatchers.IO) {
                            BlackBoxCore.get().deleteUser(profileId)
                        }
                    }
                    result.onSuccess {
                        if (activeProfile == profileId) activeProfile = 0
                        toast(getString(R.string.container_space_deleted))
                        refreshScreen()
                    }.onFailure {
                        showError(it.message ?: getString(R.string.container_remove_failed))
                    }
                }
            }
            .show()
    }

    private fun createSpace() {
        lifecycleScope.launch {
            val created = runCatching {
                withContext(Dispatchers.IO) {
                    val core = BlackBoxCore.get()
                    val ids = core.getUsers().map { it.id }.filter { it >= 0 }
                    val newId = (ids.maxOrNull() ?: -1) + 1
                    val user = core.createUser(newId)
                        ?: error(getString(R.string.container_space_create_failed))
                    user.id
                }
            }
            created.onSuccess { id ->
                activeProfile = id
                toast(getString(R.string.container_space_created, getString(R.string.container_space_number, id + 1)))
                refreshScreen()
            }.onFailure {
                showError(it.message ?: getString(R.string.container_space_create_failed))
            }
        }
    }

    private fun launchApp(packageName: String) {
        runCatching {
            BlackBoxCore.get().launchApk(packageName, activeProfile)
        }.onSuccess { launched ->
            if (!launched) toast(getString(R.string.container_launch_failed))
        }.onFailure {
            toast(it.message ?: getString(R.string.container_launch_failed))
        }
    }

    private fun confirmRemoveApp(app: VirtualApp) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.container_remove_app_title)
            .setMessage(getString(R.string.container_remove_app_body, app.label))
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.container_remove) { _, _ ->
                lifecycleScope.launch {
                    val result = runCatching {
                        withContext(Dispatchers.IO) {
                            BlackBoxCore.get().uninstallPackageAsUser(app.packageName, activeProfile)
                        }
                    }
                    result.onSuccess {
                        toast(getString(R.string.container_app_removed))
                        refreshScreen()
                    }.onFailure {
                        showError(it.message ?: getString(R.string.container_remove_failed))
                    }
                }
            }
            .show()
    }

    private fun pinHomeShortcut(app: VirtualApp) {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(this)) {
            toast(getString(R.string.container_shortcuts_unsupported))
            return
        }
        runCatching {
            val bitmap = (app.icon ?: packageManager.defaultActivityIcon)
                .toBitmap(dp(128), dp(128))
            val intent = Intent(this, ContainerShortcutActivity::class.java)
                .setAction(ACTION_LAUNCH_CONTAINER_APP)
                .putExtra(ContainerShortcutActivity.EXTRA_USER_ID, activeProfile)
                .putExtra(ContainerShortcutActivity.EXTRA_PACKAGE, app.packageName)
            val profileLabel = if (activeProfile == 0) {
                getString(R.string.container_main_space)
            } else {
                getString(R.string.container_space_number, activeProfile + 1)
            }
            val shortcut = ShortcutInfoCompat.Builder(
                this,
                "virtual_${activeProfile}_${app.packageName}",
            )
                .setShortLabel(app.label.take(24))
                .setLongLabel("${app.label} · $profileLabel")
                .setIcon(IconCompat.createWithBitmap(bitmap))
                .setIntent(intent)
                .build()
            check(ShortcutManagerCompat.requestPinShortcut(this, shortcut, null)) {
                getString(R.string.container_shortcut_request_failed)
            }
            toast(getString(R.string.container_shortcut_requested))
        }.onFailure {
            toast(it.message ?: getString(R.string.container_shortcut_request_failed))
        }
    }

    private fun showError(message: String) {
        if (isFinishing || isDestroyed) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.container_profile_error_title)
            .setMessage(message)
            .setPositiveButton(R.string.action_close, null)
            .show()
    }

    private fun actionButton(label: Int): MaterialButton =
        MaterialButton(this).apply {
            setText(label)
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(48)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            textSize = 12f
            insetTop = 0
            insetBottom = 0
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }

    private fun smallAction(label: Int): MaterialButton =
        MaterialButton(this).apply {
            setText(label)
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            maxWidth = dp(88)
            minHeight = dp(40)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            insetTop = 0
            insetBottom = 0
            setPadding(dp(4), 0, dp(4), 0)
            textSize = 11f
        }

    private fun matchWidth(top: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            if (top > 0) topMargin = dp(top)
        }

    private fun toast(message: String) {
        if (!isFinishing && !isDestroyed) {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val ACTION_LAUNCH_CONTAINER_APP = "ru.ivanivorontsov.antipain.action.LAUNCH_VIRTUAL_APP"
        const val EXTRA_ADD_PACKAGE = "container_add_package"
        private const val MENU_PIN = 1
        private const val MENU_REMOVE = 2
    }
}
