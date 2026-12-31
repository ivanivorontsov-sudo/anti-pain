package ru.ivanivorontsov.antipain

import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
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
import java.io.File

/**
 * Apps run inside the embedded BlackBox virtual Android runtime.
 * One virtual user is one independent space with its own app data.
 */
class ContainerActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var profileBar: LinearLayout
    private lateinit var appsHost: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var spaceTitle: TextView
    private var allVirtualApps: List<VirtualApp> = emptyList()
    private lateinit var addAppsButton: MaterialButton
    private lateinit var newSpaceButton: MaterialButton
    private lateinit var googleServicesButton: MaterialButton
    private lateinit var microGButton: MaterialButton
    private lateinit var microGSettingsButton: MaterialButton

    private var googleServicesSupportedOnDevice = false
    private var googleServicesInstalledInProfile = false
    private var activeProfile = 0
    private var profileIds: List<Int> = listOf(0)
    private var refreshing = false
    private var pendingPackage: String? = null
    private var pendingImportHandled = false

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
        requestNotificationPermissionIfNeeded()
        refreshScreen()
    }

    /**
     * Guest notifications are posted by Clone Studio, so they need the host's
     * notification permission on Android 13+.
     */
    private fun requestNotificationPermissionIfNeeded() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) return
        if (notificationPermissionAsked) return
        val prefs = getSharedPreferences(BackgroundSettings.PREFS, MODE_PRIVATE)
        if (prefs.getBoolean(KEY_NOTIFICATION_ASKED, false)) return
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        notificationPermissionAsked = true
        prefs.edit().putBoolean(KEY_NOTIFICATION_ASKED, true).apply()
        notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    private var notificationPermissionAsked = false

    private val notificationPermissionLauncher =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted && !BackgroundSettings.notificationsEnabled(this)) {
                toast(getString(R.string.settings_notification_permission_denied))
            }
        }

    private fun buildScreen() {
        val root = android.widget.FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.rgb(239, 242, 255))
        }
        val scroll = ScrollView(this).apply {
            clipToPadding = false
            setPadding(0, 0, 0, dp(96))
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(24))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        spaceTitle = TextView(this).apply {
            setTextAppearance(R.style.Text_AntiPainClone_BrandTitle)
            text = getString(R.string.container_main_space)
            setTextColor(android.graphics.Color.rgb(35, 40, 58))
            setOnClickListener { showSpaceMenu(this) }
        }
        header.addView(spaceTitle, LinearLayout.LayoutParams(0, dp(52), 1f))
        val spaceArrow = TextView(this).apply {
            text = "⌄"
            textSize = 25f
            setTextColor(android.graphics.Color.rgb(35, 40, 58))
            gravity = Gravity.CENTER
            setPadding(dp(8), 0, dp(12), 0)
            setOnClickListener { showSpaceMenu(this) }
        }
        header.addView(spaceArrow)
        val menuButton = TextView(this).apply {
            text = "⋮"
            textSize = 28f
            setTextColor(android.graphics.Color.rgb(35, 40, 58))
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(4), 0)
            setOnClickListener { showMainMenu(this) }
        }
        header.addView(menuButton, LinearLayout.LayoutParams(dp(48), dp(52)))
        column.addView(header, matchWidth())

        searchInput = EditText(this).apply {
            hint = getString(R.string.container_search_apps)
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT
            textSize = 15f
            setPadding(dp(16), 0, dp(16), 0)
            setBackgroundResource(R.drawable.bg_search)
            setTextColor(android.graphics.Color.rgb(35, 40, 58))
            setHintTextColor(android.graphics.Color.GRAY)
            doAfterTextChanged { renderApps(allVirtualApps) }
        }
        column.addView(searchInput, matchWidth(top = 12))

        statusText = TextView(this).apply {
            setTextAppearance(R.style.Text_AntiPainClone_Caption)
            setPadding(dp(4), dp(8), dp(4), dp(4))
            visibility = View.GONE
        }
        column.addView(statusText, matchWidth())

        profileBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        column.addView(profileBar, matchWidth())

        appsHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        column.addView(appsHost, matchWidth(top = 18))

        microGButton = actionButton(R.string.container_microg_install).apply {
            setOnClickListener { installMicroG() }
        }
        microGSettingsButton = actionButton(R.string.container_microg_settings).apply {
            visibility = View.GONE
            setOnClickListener { openMicroGSettings() }
        }
        val microGRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(microGButton, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(microGSettingsButton, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
            })
        }
        column.addView(microGRow, matchWidth(top = 12))

        googleServicesButton = actionButton(R.string.container_google_services).apply {
            visibility = View.GONE
            setOnClickListener { connectGoogleServices() }
        }
        addAppsButton = actionButton(R.string.container_add_apps).apply {
            visibility = View.GONE
            setOnClickListener { chooseApps() }
        }
        newSpaceButton = actionButton(R.string.container_create_space).apply {
            visibility = View.GONE
            setOnClickListener { createSpace() }
        }

        scroll.addView(column)
        root.addView(scroll, android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        val fab = com.google.android.material.floatingactionbutton.FloatingActionButton(this).apply {
            setImageResource(android.R.drawable.ic_input_add)
            contentDescription = getString(R.string.container_add_apps)
            backgroundTintList = android.content.res.ColorStateList.valueOf(
                android.graphics.Color.rgb(72, 112, 238),
            )
            imageTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
            setOnClickListener { chooseApps() }
        }
        val fabParams = android.widget.FrameLayout.LayoutParams(dp(64), dp(64), Gravity.BOTTOM or Gravity.END)
        fabParams.setMargins(0, 0, dp(24), dp(24))
        root.addView(fab, fabParams)
        setContentView(root)
    }

    private fun showSpaceMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            profileIds.forEach { id ->
                val label = if (id == 0) getString(R.string.container_main_space)
                    else getString(R.string.container_space_number, id + 1)
                menu.add(0, 1000 + id, id, if (id == activeProfile) "✓ $label" else label)
            }
            menu.add(1, 2000, 100, getString(R.string.container_create_space))
            profileIds.filter { it != 0 }.forEach { id ->
                menu.add(2, 3000 + id, 200 + id, getString(R.string.container_delete_space) +
                    " · " + getString(R.string.container_space_number, id + 1))
            }
            setOnMenuItemClickListener { item ->
                when {
                    item.groupId == 0 -> { activeProfile = item.itemId - 1000; refreshScreen(); true }
                    item.itemId == 2000 -> { createSpace(); true }
                    item.groupId == 2 -> { confirmDeleteSpace(item.itemId - 3000); true }
                    else -> false
                }
            }
            show()
        }
    }

    private fun showMainMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, getString(R.string.container_google_services))
            menu.add(0, 4, 3, getString(R.string.container_microg_install))
            menu.add(0, 5, 4, getString(R.string.container_microg_settings))
            menu.add(0, 2, 1, getString(R.string.container_create_space))
            menu.add(0, 3, 2, getString(R.string.container_add_apps))
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> connectGoogleServices()
                    2 -> createSpace()
                    3 -> chooseApps()
                    4 -> installMicroG()
                    5 -> openMicroGSettings()
                }
                true
            }
            show()
        }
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
                        microGInstalled = MicroGInstaller.isInstalled(selected),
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
                statusText.visibility = View.GONE
                addAppsButton.isEnabled = true
                newSpaceButton.isEnabled = true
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
                microGSettingsButton.visibility = if (state.microGInstalled) View.VISIBLE else View.GONE
                microGButton.setText(
                    if (state.microGInstalled) R.string.container_microg_update else R.string.container_microg_install,
                )
                renderProfiles()
                renderApps(state.apps)
                importPendingPackageIfNeeded()
            }.onFailure { error ->
                statusText.visibility = View.VISIBLE
                statusText.text = getString(
                    R.string.container_status_failed,
                    error.message ?: error.javaClass.simpleName,
                )
                profileBar.removeAllViews()
                appsHost.removeAllViews()
                addAppsButton.isEnabled = false
                newSpaceButton.isEnabled = false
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
        val microGInstalled: Boolean,
    )

    private fun renderProfiles() {
        spaceTitle.text = if (activeProfile == 0) getString(R.string.container_main_space)
            else getString(R.string.container_space_number, activeProfile + 1)
        // The active profile is presented as a compact Space selector in the header.
        // Keep profileBar available for compatibility with the existing state flow.
        profileBar.removeAllViews()
    }

    private fun renderApps(apps: List<VirtualApp>) {
        allVirtualApps = apps
        appsHost.removeAllViews()
        val query = if (::searchInput.isInitialized) searchInput.text?.toString()?.trim().orEmpty() else ""
        val filtered = apps.filter {
            query.isEmpty() || it.label.contains(query, true) || it.packageName.contains(query, true)
        }
        if (filtered.isEmpty()) {
            appsHost.addView(TextView(this).apply {
                setTextAppearance(R.style.Text_AntiPainClone_Detail)
                text = if (apps.isEmpty()) getString(R.string.container_no_apps)
                    else getString(R.string.empty_apps)
                gravity = Gravity.CENTER
                setPadding(0, dp(42), 0, dp(42))
            }, matchWidth())
            return
        }

        val screenWidth = resources.displayMetrics.widthPixels - dp(40)
        val columns = if (screenWidth >= dp(520)) 4 else 3
        var row: LinearLayout? = null
        filtered.forEachIndexed { index, app ->
            if (index % columns == 0) {
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.TOP
                }
                appsHost.addView(row, matchWidth(top = if (index == 0) 0 else 10))
            }
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(10), dp(6), dp(8))
                setBackgroundResource(R.drawable.bg_card_ripple)
                isClickable = app.launchable
                isFocusable = app.launchable
                if (app.launchable) setOnClickListener { launchApp(app.packageName) }
                setOnLongClickListener {
                    showAppMenu(this, app)
                    true
                }
            }
            tile.addView(ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(58), dp(58))
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = app.label
                setImageDrawable(app.icon ?: packageManager.defaultActivityIcon)
            })
            tile.addView(TextView(this).apply {
                setTextAppearance(R.style.Text_AntiPainClone_ItemTitle)
                text = app.label
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                textSize = 12f
                setPadding(0, dp(7), 0, 0)
            }, matchWidth())
            if (!app.launchable) {
                tile.alpha = 0.55f
            }
            val params = LinearLayout.LayoutParams(0, dp(112), 1f).apply {
                marginEnd = if ((index + 1) % columns == 0) 0 else dp(10)
            }
            row?.addView(tile, params)
        }
        val remainder = filtered.size % columns
        if (remainder != 0) {
            repeat(columns - remainder) {
                row?.addView(View(this), LinearLayout.LayoutParams(0, dp(112), 1f))
            }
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

    private fun installMicroG() {
        val targetProfile = activeProfile
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.container_microg_title)
            .setMessage(R.string.container_microg_confirm)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.container_microg_install) { _, _ ->
                microGButton.isEnabled = false
                lifecycleScope.launch {
                    val result = runCatching {
                        withContext(Dispatchers.IO) {
                            MicroGInstaller(applicationContext).install(targetProfile) { step ->
                                runOnUiThread {
                                    statusText.visibility = View.VISIBLE
                                    statusText.text = getString(R.string.container_microg_progress, step)
                                }
                            }
                        }
                    }
                    microGButton.isEnabled = true
                    statusText.visibility = View.GONE
                    result.onSuccess { bundle ->
                        toast(getString(R.string.container_microg_done, bundle.version))
                        AppRepository.invalidate()
                        lifecycleScope.launch(Dispatchers.IO) { MicroGInstaller.startPushService(targetProfile) }
                        refreshScreen()
                    }.onFailure {
                        showError(getString(R.string.container_microg_failed, it.message ?: it.javaClass.simpleName))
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

    private fun openMicroGSettings() {
        if (!MicroGInstaller.openSettings(activeProfile)) {
            toast(getString(R.string.container_microg_settings_failed))
        }
    }

    private fun launchApp(packageName: String) {
        val pushProfile = activeProfile
        lifecycleScope.launch(Dispatchers.IO) { MicroGInstaller.startPushService(pushProfile) }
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
        private const val KEY_NOTIFICATION_ASKED = "notification_permission_asked"
        const val ACTION_LAUNCH_CONTAINER_APP = "ru.ivanivorontsov.antipain.action.LAUNCH_VIRTUAL_APP"
        const val EXTRA_ADD_PACKAGE = "container_add_package"
        private const val MENU_PIN = 1
        private const val MENU_REMOVE = 2
    }
}
