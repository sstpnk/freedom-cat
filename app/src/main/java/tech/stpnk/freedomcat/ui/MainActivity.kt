package tech.stpnk.freedomcat.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.RemoteException
import android.view.KeyEvent
import android.view.MenuItem
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.IdRes
import androidx.core.app.ActivityCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.core.content.ContextCompat
import androidx.preference.PreferenceDataStore
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.navigation.NavigationView
import com.google.android.material.snackbar.Snackbar
import tech.stpnk.freedomcat.BuildConfig
import tech.stpnk.freedomcat.GroupType
import tech.stpnk.freedomcat.Key
import tech.stpnk.freedomcat.R
import tech.stpnk.freedomcat.FreedomCatApp
import tech.stpnk.freedomcat.aidl.IServiceBridge
import tech.stpnk.freedomcat.aidl.SpeedDisplayData
import tech.stpnk.freedomcat.aidl.TrafficData
import tech.stpnk.freedomcat.bg.BaseService
import tech.stpnk.freedomcat.bg.ServiceBridge
import tech.stpnk.freedomcat.database.DataStore
import tech.stpnk.freedomcat.database.GroupManager
import tech.stpnk.freedomcat.database.ProfileManager
import tech.stpnk.freedomcat.database.ProxyGroup
import tech.stpnk.freedomcat.database.SubscriptionBean
import tech.stpnk.freedomcat.database.preference.OnPreferenceDataStoreChangeListener
import tech.stpnk.freedomcat.databinding.LayoutMainBinding
import tech.stpnk.freedomcat.fmt.AbstractBean
import tech.stpnk.freedomcat.fmt.KryoConverters
import tech.stpnk.freedomcat.fmt.PluginEntry
import tech.stpnk.freedomcat.group.GroupInterfaceAdapter
import tech.stpnk.freedomcat.group.GroupUpdater
import tech.stpnk.freedomcat.ktx.alert
import tech.stpnk.freedomcat.ktx.isPreview
import tech.stpnk.freedomcat.ktx.launchCustomTab
import tech.stpnk.freedomcat.ktx.onMainDispatcher
import tech.stpnk.freedomcat.ktx.parseProxies
import tech.stpnk.freedomcat.ktx.readableMessage
import tech.stpnk.freedomcat.ktx.runOnDefaultDispatcher
import tech.stpnk.freedomcat.core.utils.Util

class MainActivity : ThemedActivity(),
    ServiceBridge.Callback,
    OnPreferenceDataStoreChangeListener,
    NavigationView.OnNavigationItemSelectedListener {

    lateinit var binding: LayoutMainBinding
    lateinit var navigation: NavigationView

    companion object {
        const val EXTRA_NAV_ID = "navigate_to"
        private const val TV_HOME_FRAGMENT_CLASS = "tech.stpnk.freedomcat.ui.TvHomeFragment"
        private var updateAutoCheckStarted = false
    }

    private lateinit var appUpdater: AppUpdater
    private var serviceControlsVisible = false
    private val unknownSourcesSettings =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (::appUpdater.isInitialized) {
                appUpdater.installDownloadedUpdateIfAllowed()
            }
        }

    interface StatusAwareFragment {
        fun onServiceStateChanged(state: BaseService.State)
        fun onSpeedUpdated(stats: SpeedDisplayData)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = LayoutMainBinding.inflate(layoutInflater)
        binding.fab.initProgress(binding.fabProgress)
        if (themeResId !in intArrayOf(
                R.style.Theme_FreedomCat_Black
            )
        ) {
            navigation = binding.navView
            binding.drawerLayout.removeView(binding.navViewBlack)
        } else {
            navigation = binding.navViewBlack
            binding.drawerLayout.removeView(binding.navView)
        }
        navigation.setNavigationItemSelectedListener(this)

        if (savedInstanceState == null) {
            val navId = intent?.getIntExtra(EXTRA_NAV_ID, 0) ?: 0
            displayFragmentWithId(if (navId != 0) navId else R.id.nav_configuration)
        }
        onBackPressedDispatcher.addCallback {
            val fragment = supportFragmentManager.findFragmentById(R.id.fragment_holder)
            if (fragment is ConfigurationFragment || fragment.isTvHomeFragment()) {
                moveTaskToBack(true)
            } else {
                displayFragmentWithId(R.id.nav_configuration)
            }
        }

        binding.fab.setOnClickListener {
            toggleServiceFromUi()
        }
        binding.stats.setOnClickListener { if (DataStore.serviceState.connected) binding.stats.testConnection() }

        setContentView(binding.root)
        if (savedInstanceState != null) {
            serviceControlsVisible =
                supportFragmentManager.findFragmentById(R.id.fragment_holder) is ConfigurationFragment
            applyServiceControlsVisibility()
        }
        changeState(BaseService.State.Idle)
        connection.connect(this, this)
        DataStore.configurationStore.registerChangeListener(this)
        GroupManager.userInterface = GroupInterfaceAdapter(this)
        appUpdater = AppUpdater(this, unknownSourcesSettings)

        if (intent?.action == Intent.ACTION_VIEW) {
            onNewIntent(intent)
        }

        refreshNavMenu()

        // sdk 33 notification
        if (Build.VERSION.SDK_INT >= 33) {
            val checkPermission =
                ContextCompat.checkSelfPermission(this@MainActivity, POST_NOTIFICATIONS)
            if (checkPermission != PackageManager.PERMISSION_GRANTED) {
                //动态申请
                ActivityCompat.requestPermissions(
                    this@MainActivity, arrayOf(POST_NOTIFICATIONS), 0
                )
            }
        }

        if (isPreview) {
            MaterialAlertDialogBuilder(this)
                .setTitle(BuildConfig.PRE_VERSION_NAME)
                .setMessage(R.string.preview_version_hint)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }

        if (!BuildConfig.DEBUG && !updateAutoCheckStarted) {
            updateAutoCheckStarted = true
            appUpdater.checkOnStartup()
        }
    }

    fun refreshNavMenu() {
        if (::navigation.isInitialized) {
            navigation.menu.findItem(R.id.nav_app_proxy)?.title = appProxyMenuTitle()
        }
    }

    private fun appProxyMenuTitle(): String {
        val mode = when {
            !DataStore.proxyApps -> R.string.vpn_mode_full
            !DataStore.bypass -> R.string.vpn_mode_proxy
            else -> R.string.vpn_mode_bypass
        }
        return getString(R.string.vpn_mode) + ": " + getString(mode)
    }

    fun checkForUpdatesManually() {
        appUpdater.checkManually()
    }

    override fun onResume() {
        super.onResume()
        refreshNavMenu()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)

        val navId = intent.getIntExtra(EXTRA_NAV_ID, 0)
        if (navId != 0) {
            displayFragmentWithId(navId)
        }

        val uri = intent.data ?: return

        runOnDefaultDispatcher {
            if (uri.scheme == "sn" && uri.host == "subscription" || uri.scheme == "clash") {
                importSubscription(uri)
            } else {
                importProfile(uri)
            }
        }
    }

    fun urlTest(): Int {
        if (!DataStore.serviceState.connected || connection.service == null) {
            error("not started")
        }
        return connection.service!!.urlTest()
    }

    fun toggleServiceFromUi() {
        if (DataStore.serviceState.canStop) {
            FreedomCatApp.stopService()
        } else {
            connect.launch(null)
        }
    }

    suspend fun importSubscription(uri: Uri) {
        val group: ProxyGroup

        val url = uri.getQueryParameter("url")
        if (!url.isNullOrBlank()) {
            group = ProxyGroup(type = GroupType.SUBSCRIPTION)
            val subscription = SubscriptionBean()
            group.subscription = subscription

            // cleartext format
            subscription.link = url
            group.name = uri.getQueryParameter("name")
        } else {
            val data = uri.encodedQuery.takeIf { !it.isNullOrBlank() } ?: return
            try {
                group = KryoConverters.deserialize(
                    ProxyGroup().apply { export = true }, Util.zlibDecompress(Util.b64Decode(data))
                ).apply {
                    export = false
                }
            } catch (e: Exception) {
                onMainDispatcher {
                    alert(e.readableMessage).show()
                }
                return
            }
        }

        val name = group.name.takeIf { !it.isNullOrBlank() } ?: group.subscription?.link
        ?: group.subscription?.token
        if (name.isNullOrBlank()) return

        group.name = group.name.takeIf { !it.isNullOrBlank() }
            ?: ("Subscription #" + System.currentTimeMillis())

        onMainDispatcher {

            displayFragmentWithId(R.id.nav_configuration)

            MaterialAlertDialogBuilder(this@MainActivity).setTitle(R.string.subscription_import)
                .setMessage(getString(R.string.subscription_import_message, name))
                .setPositiveButton(R.string.yes) { _, _ ->
                    runOnDefaultDispatcher {
                        finishImportSubscription(group)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()

        }

    }

    private suspend fun finishImportSubscription(subscription: ProxyGroup) {
        GroupManager.createGroup(subscription)
        GroupUpdater.startUpdate(subscription, true)
    }

    suspend fun importProfile(uri: Uri) {
        val profile = try {
            parseProxies(uri.toString()).getOrNull(0) ?: error(getString(R.string.no_proxies_found))
        } catch (e: Exception) {
            onMainDispatcher {
                alert(e.readableMessage).show()
            }
            return
        }

        onMainDispatcher {
            MaterialAlertDialogBuilder(this@MainActivity).setTitle(R.string.profile_import)
                .setMessage(getString(R.string.profile_import_message, profile.displayName()))
                .setPositiveButton(R.string.yes) { _, _ ->
                    runOnDefaultDispatcher {
                        finishImportProfile(profile)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

    }

    private suspend fun finishImportProfile(profile: AbstractBean) {
        val targetId = DataStore.selectedGroupForImport()

        ProfileManager.createProfile(targetId, profile)

        onMainDispatcher {
            displayFragmentWithId(R.id.nav_configuration)

            snackbar(resources.getQuantityString(R.plurals.added, 1, 1)).show()
        }
    }

    override fun missingPlugin(profileName: String, pluginName: String) {
        val pluginEntity = PluginEntry.find(pluginName)

        // unknown exe or neko plugin
        if (pluginEntity == null) {
            snackbar(getString(R.string.plugin_unknown, pluginName)).show()
            return
        }

        // official exe

        MaterialAlertDialogBuilder(this).setTitle(R.string.missing_plugin)
            .setMessage(
                getString(
                    R.string.profile_requiring_plugin, profileName, pluginEntity.displayName
                )
            )
            .setPositiveButton(R.string.action_download) { _, _ ->
                showDownloadDialog(pluginEntity)
            }
            .setNeutralButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.action_learn_more) { _, _ ->
                launchCustomTab("https://matsuridayo.github.io/nb4a-plugin/")
            }
            .show()
    }

    private fun showDownloadDialog(pluginEntry: PluginEntry) {
        var index = 0
        var playIndex = -1
        var fdroidIndex = -1

        val items = mutableListOf<String>()
        if (pluginEntry.downloadSource.playStore) {
            items.add(getString(R.string.install_from_play_store))
            playIndex = index++
        }
        if (pluginEntry.downloadSource.fdroid) {
            items.add(getString(R.string.install_from_fdroid))
            fdroidIndex = index++
        }

        items.add(getString(R.string.download))
        val downloadIndex = index

        MaterialAlertDialogBuilder(this).setTitle(pluginEntry.name)
            .setItems(items.toTypedArray()) { _, which ->
                when (which) {
                    playIndex -> launchCustomTab("https://play.google.com/store/apps/details?id=${pluginEntry.packageName}")
                    fdroidIndex -> launchCustomTab("https://f-droid.org/packages/${pluginEntry.packageName}/")
                    downloadIndex -> launchCustomTab(pluginEntry.downloadSource.downloadLink)
                }
            }
            .show()
    }

    override fun onNavigationItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.nav_app_proxy) {
            binding.drawerLayout.closeDrawers()
            startActivity(Intent(this, AppManagerActivity::class.java))
            return true
        }
        if (item.isChecked) binding.drawerLayout.closeDrawers() else {
            return displayFragmentWithId(item.itemId)
        }
        return true
    }


    @SuppressLint("CommitTransaction")
    fun displayFragment(fragment: Fragment) {
        serviceControlsVisible = fragment is ConfigurationFragment
        applyServiceControlsVisibility()
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_holder, fragment)
            .commitAllowingStateLoss()
        binding.drawerLayout.closeDrawers()
    }

    private fun applyServiceControlsVisibility() {
        binding.stats.allowShow = serviceControlsVisible
        binding.stats.isVisible = serviceControlsVisible
        binding.fab.isVisible = serviceControlsVisible
        binding.fabProgress.isVisible = serviceControlsVisible && binding.fabProgress.isVisible
        if (serviceControlsVisible) {
            binding.fab.show()
            binding.stats.changeState(DataStore.serviceState)
        } else {
            binding.stats.performHide()
            binding.fabProgress.isVisible = false
        }
    }

    fun displayFragmentWithId(@IdRes id: Int): Boolean {
        when (id) {
            R.id.nav_configuration -> {
                displayFragment(createConfigurationFragment())
            }

            R.id.nav_auto_switch -> displayFragment(AutoSwitchFragment())
            R.id.nav_route -> displayFragment(RouteFragment())
            R.id.nav_settings -> displayFragment(SettingsFragment())
            R.id.nav_backup -> displayFragment(BackupFragment())
            R.id.nav_logcat -> displayFragment(LogcatFragment())
            R.id.nav_about -> displayFragment(AboutFragment())

            else -> return false
        }
        navigation.menu.findItem(id).isChecked = true
        return true
    }

    fun displayConfigurationList() {
        displayFragment(ConfigurationFragment())
        navigation.menu.findItem(R.id.nav_configuration).isChecked = true
    }

    private fun createConfigurationFragment(): Fragment {
        if (FreedomCatApp.isTv) {
            try {
                val fragment = Class.forName(TV_HOME_FRAGMENT_CLASS)
                    .getDeclaredConstructor()
                    .newInstance()
                if (fragment is Fragment) return fragment
            } catch (_: ReflectiveOperationException) {
                // The phone APK can still run on TV devices; keep the legacy list as fallback.
            }
        }
        return ConfigurationFragment()
    }

    private fun Fragment?.isTvHomeFragment(): Boolean {
        return this?.javaClass?.name == TV_HOME_FRAGMENT_CLASS
    }

    private fun changeState(
        state: BaseService.State,
        msg: String? = null,
        animate: Boolean = false,
    ) {
        DataStore.serviceState = state

        binding.fab.changeState(state, DataStore.serviceState, animate)
        if (serviceControlsVisible) {
            binding.stats.changeState(state)
        } else {
            binding.stats.performHide()
        }
        (supportFragmentManager.findFragmentById(R.id.fragment_holder) as? StatusAwareFragment)
            ?.onServiceStateChanged(state)
        if (msg != null) snackbar(getString(R.string.vpn_error, msg)).show()
    }

    override fun snackbarInternal(text: CharSequence): Snackbar {
        return Snackbar.make(binding.coordinator, text, Snackbar.LENGTH_LONG).apply {
            if (serviceControlsVisible && binding.fab.isShown) {
                anchorView = binding.fab
            }
            // TODO
        }
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {
        changeState(state, msg, true)
    }

    val connection = ServiceBridge(ServiceBridge.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND, true)
    override fun onServiceConnected(service: IServiceBridge) = changeState(
        try {
            BaseService.State.values()[service.state]
        } catch (_: RemoteException) {
            BaseService.State.Idle
        }
    )

    override fun onServiceDisconnected() = changeState(BaseService.State.Idle)
    override fun onBinderDied() {
        connection.disconnect(this)
        connection.connect(this, this)
    }

    private val connect = registerForActivityResult(VpnRequestActivity.StartService()) {
        if (it) snackbar(R.string.vpn_permission_denied).show()
    }

    // may NOT called when app is in background
    // ONLY do UI update here, write DB in bg process
    override fun cbSpeedUpdate(stats: SpeedDisplayData) {
        binding.stats.updateSpeed(stats.txRateProxy, stats.rxRateProxy)
        (supportFragmentManager.findFragmentById(R.id.fragment_holder) as? StatusAwareFragment)
            ?.onSpeedUpdated(stats)
    }

    override fun cbTrafficUpdate(data: TrafficData) {
        runOnDefaultDispatcher {
            ProfileManager.postUpdate(data)
        }
    }

    override fun cbSelectorUpdate(id: Long) {
        val old = DataStore.selectedProxy
        DataStore.selectedProxy = id
        DataStore.currentProfile = id
        runOnDefaultDispatcher {
            ProfileManager.postUpdate(old, true)
            ProfileManager.postUpdate(id, true)
        }
    }

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
        when (key) {
            Key.SERVICE_MODE -> onBinderDied()
            Key.PROXY_APPS, Key.BYPASS_MODE, Key.INDIVIDUAL -> {
                if (DataStore.serviceState.canStop) {
                    snackbar(getString(R.string.need_reload)).setAction(R.string.apply) {
                        FreedomCatApp.reloadService()
                    }.show()
                }
            }
        }
    }

    override fun onStart() {
        connection.updateConnectionId(ServiceBridge.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND)
        super.onStart()
    }

    override fun onStop() {
        connection.updateConnectionId(ServiceBridge.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
        super.onStop()
    }

    override fun onDestroy() {
        super.onDestroy()
        GroupManager.userInterface = null
        DataStore.configurationStore.unregisterChangeListener(this)
        connection.disconnect(this)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (super.onKeyDown(keyCode, event)) return true
                binding.drawerLayout.open()
                navigation.requestFocus()
            }

            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (binding.drawerLayout.isOpen) {
                    binding.drawerLayout.close()
                    return true
                }
            }
        }

        if (super.onKeyDown(keyCode, event)) return true
        if (binding.drawerLayout.isOpen) return false

        val fragment =
            supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment
        return fragment != null && fragment.onKeyDown(keyCode, event)
    }

}
