package coneckin.id.biz.id

import android.Manifest
import android.content.Intent
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.core.net.toUri
import coneckin.id.biz.id.ui.theme.ConeckinTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class MainActivity : ComponentActivity() {
    private var autoLogin by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        autoLogin = savedInstanceState == null &&
            intent?.getBooleanExtra(EXTRA_AUTO_LOGIN, false) == true
        if (autoLogin) intent?.removeExtra(EXTRA_AUTO_LOGIN)
        setContent {
            ConeckinTheme {
                ConeckinApp(
                    autoLogin = autoLogin,
                    onAutoLoginHandled = {
                        autoLogin = false
                        intent?.removeExtra(EXTRA_AUTO_LOGIN)
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_AUTO_LOGIN, false)) {
            intent.removeExtra(EXTRA_AUTO_LOGIN)
            autoLogin = true
        }
    }

    companion object {
        const val EXTRA_AUTO_LOGIN = "auto_login"
    }
}

enum class Screen { HOME, ADD, EDIT, SETTINGS, MANUAL }
enum class StatusAction { NONE, PORTAL, WIFI }
enum class StatusTone { NEUTRAL, SUCCESS, ERROR }

private sealed interface PendingAuth {
    data class Edit(val accountId: String) : PendingAuth
    data class Delete(val accountId: String) : PendingAuth
    data object Export : PendingAuth
    data object ChangePin : PendingAuth
}

@Composable
fun ConeckinApp(autoLogin: Boolean, onAutoLoginHandled: () -> Unit) {
    val context = LocalContext.current
    val store = remember { AccountStore(context) }
    val cache = remember { RemoteCache(context) }
    val portalLogin = remember { PortalLogin(context) }
    val scope = rememberCoroutineScope()

    var data by remember { mutableStateOf(store.load()) }
    var loadFailed by remember { mutableStateOf(store.lastLoadFailed) }
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    var editingAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    var manualHost by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var statusTone by remember { mutableStateOf(StatusTone.NEUTRAL) }
    var statusAction by remember { mutableStateOf(StatusAction.NONE) }
    var failedHost by remember { mutableStateOf<String?>(null) }
    var unknownHost by remember { mutableStateOf<String?>(null) }
    var reportEnabled by remember { mutableStateOf(ReportSettings.isEnabled(context)) }
    var portalNotifyEnabled by remember {
        mutableStateOf(
            PortalMonitor.isEnabled(context) && PortalMonitor.hasNotificationPermission(context)
        )
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && PortalMonitor.hasNotificationPermission(context)) {
            val registered = PortalMonitor.setEnabled(context, true)
            portalNotifyEnabled = registered
            Toast.makeText(
                context,
                if (registered) "Deteksi portal otomatis diaktifkan."
                else "Gagal mendaftarkan pemantauan portal. Coba lagi nanti.",
                Toast.LENGTH_SHORT
            ).show()
        } else {
            PortalMonitor.setEnabled(context, false)
            portalNotifyEnabled = false
            Toast.makeText(
                context,
                "Izin notifikasi diperlukan untuk deteksi portal otomatis.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    var remote by remember { mutableStateOf(cache.config()) }
    var refreshing by remember { mutableStateOf(false) }
    var refreshNote by remember { mutableStateOf("") }

    val appCode = remember { appVersionCode(context) }
    val appName = remember { appVersionName(context) }
    val r = remote
    val updateAvailable = r?.latestCode?.let { it > appCode } == true
    val unsupported = r != null && r.minSupportedCode > appCode
    val updateText = when {
        unsupported -> "Versi aplikasi ini sudah terlalu lama. Perbarui agar tetap berfungsi."
        updateAvailable -> "Tersedia versi baru ${r?.latestVersion.orEmpty()}."
        else -> null
    }
    var updateState by remember { mutableStateOf<UpdateUiState>(UpdateUiState.Idle) }
    var updateJob by remember { mutableStateOf<Job?>(null) }
    var deviceSecure by remember { mutableStateOf(AppLock.isDeviceSecure(context)) }
    var sessionVerified by remember { mutableStateOf(false) }
    val currentUpdateState by rememberUpdatedState(updateState)

    fun startInAppUpdate() {
        if (updateJob?.isActive == true) return
        updateState = UpdateUiState.Downloading(0L, -1L)
        updateJob = scope.launch {
            val next = AppUpdater.downloadAndVerify(context) { downloaded, total ->
                updateState = UpdateUiState.Downloading(downloaded, total)
            }
            updateState = next
            if (next is UpdateUiState.ReadyToInstall) {
                if (!AppUpdater.launchInstaller(context, next.apkFile)) {
                    updateState = UpdateUiState.Failed("Tidak dapat membuka pemasang aplikasi Android.")
                }
            }
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                sessionVerified = false
            } else if (event == Lifecycle.Event.ON_RESUME) {
                deviceSecure = AppLock.isDeviceSecure(context)
                portalNotifyEnabled = PortalMonitor.isEnabled(context) &&
                    PortalMonitor.hasNotificationPermission(context)
                PortalMonitor.syncRegistration(context)
                val state = currentUpdateState
                if (state is UpdateUiState.NeedPermission &&
                    AppUpdater.canInstallPackages(context) &&
                    state.apkFile.exists()
                ) {
                    updateState = UpdateUiState.ReadyToInstall(state.apkFile)
                    AppUpdater.launchInstaller(context, state.apkFile)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        AppUpdater.cleanupOldUpdates(context)
        PortalMonitor.syncRegistration(context)
    }

    val openUpdate = { startInAppUpdate() }

    fun persist(newData: AppData) {
        store.save(newData)
        data = newData
        loadFailed = false
    }

    // ── Export / Import ──────────────────────────────────────────────
    var pendingImport by remember { mutableStateOf<AppData?>(null) }
    var pendingImportIsPlaintext by remember { mutableStateOf(false) }
    var showExportPassphrase by remember { mutableStateOf(false) }
    var pendingExportCiphertext by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingExportCount by rememberSaveable { mutableIntStateOf(0) }
    var pendingEncryptedBackup by remember { mutableStateOf<String?>(null) }
    var hasPin by remember { mutableStateOf(AppPin.hasPin(context)) }
    var pendingAuth by remember { mutableStateOf<PendingAuth?>(null) }
    var showPinSetup by remember { mutableStateOf(false) }
    var pinSetupDismissible by remember { mutableStateOf(false) }
    var showDeviceLockRequired by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val encryptedJson = pendingExportCiphertext
        val exportedCount = pendingExportCount
        pendingExportCiphertext = null
        pendingExportCount = 0
        if (uri != null) {
            if (encryptedJson == null) {
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
                Toast.makeText(
                    context,
                    "Sesi ekspor terputus. Silakan ulangi ekspor.",
                    Toast.LENGTH_SHORT
                ).show()
                return@rememberLauncherForActivityResult
            }
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use {
                            it.write(encryptedJson.toByteArray(Charsets.UTF_8))
                        } ?: throw IllegalStateException("Tidak bisa menulis file")
                    }
                    Toast.makeText(
                        context,
                        "$exportedCount akun berhasil diekspor (terenkripsi)",
                        Toast.LENGTH_SHORT
                    ).show()
                } catch (e: Exception) {
                    runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
                    Toast.makeText(context, "Gagal menyimpan file cadangan.", Toast.LENGTH_SHORT)
                        .show()
                }
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    val raw = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            BackupCrypto.readBoundedUtf8(input)
                        }
                    }
                    if (raw == null) {
                        Toast.makeText(
                            context,
                            "Ukuran file cadangan melebihi batas (maks. 1 MB).",
                            Toast.LENGTH_SHORT
                        ).show()
                        return@launch
                    }
                    when (val inspected = BackupCrypto.inspect(raw)) {
                        BackupInspectResult.Encrypted -> {
                            pendingEncryptedBackup = raw
                        }
                        is BackupInspectResult.Plaintext -> {
                            if (inspected.data.accounts.isEmpty() ||
                                inspected.data.validImportedHosts().isEmpty()
                            ) {
                                Toast.makeText(
                                    context,
                                    "File tidak mengandung akun atau alamat portal yang valid.",
                                    Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                pendingImportIsPlaintext = true
                                pendingImport = inspected.data
                            }
                        }
                        BackupInspectResult.Invalid -> {
                            Toast.makeText(
                                context,
                                "File cadangan tidak valid atau rusak.",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                } catch (e: Exception) {
                    Toast.makeText(
                        context,
                        "File cadangan tidak valid atau rusak.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    fun executeAction(action: PendingAuth) {
        when (action) {
            is PendingAuth.Edit -> {
                editingAccountId = action.accountId
                screen = Screen.EDIT
            }

            is PendingAuth.Delete -> {
                persist(data.withoutAccount(action.accountId))
                Toast.makeText(context, "Akun dihapus", Toast.LENGTH_SHORT).show()
            }

            PendingAuth.Export -> {
                showExportPassphrase = true
            }

            PendingAuth.ChangePin -> {
                pinSetupDismissible = true
                showPinSetup = true
            }
        }
    }

    fun runProtected(action: PendingAuth) {
        if (hasPin && !sessionVerified) {
            pendingAuth = action
        } else {
            executeAction(action)
        }
    }

    fun startLogin(current: AppData) {
        if (busy) return
        busy = true
        status = "Memulai..."
        statusTone = StatusTone.NEUTRAL
        statusAction = StatusAction.NONE
        failedHost = null
        scope.launch {
            val result = try {
                portalLogin.run(current) { status = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LoginResult.Failed("Terjadi kesalahan: ${e.javaClass.simpleName}")
            }
            status = result.toText()
            statusTone = when (result) {
                is LoginResult.Success, LoginResult.AlreadyOnline -> {
                    PortalMonitor.onConnected(context)
                    StatusTone.SUCCESS
                }
                is LoginResult.UnknownPortal, is LoginResult.Failed, LoginResult.NoWifi ->
                    StatusTone.ERROR
            }
            if (reportEnabled) {
                Reporter.fromResult(result)?.let { (host, code) ->
                    scope.launch {
                        Reporter.enqueue(context, host, code)
                        Reporter.flush(context)
                    }
                }
            }
            when (result) {
                is LoginResult.UnknownPortal -> {
                    val safe = normalizeHost(result.host)
                    if (safe != null) unknownHost = safe
                    else status = "Alamat portal yang terdeteksi tidak valid."
                }

                is LoginResult.Failed -> {
                    if (result.portalHost != null) {
                        failedHost = result.portalHost
                        statusAction = StatusAction.PORTAL
                    }
                }

                LoginResult.NoWifi -> statusAction = StatusAction.WIFI
                else -> {}
            }
            busy = false
        }
    }

    fun requestLogin() {
        if (busy) return
        if (data.accounts.isEmpty()) {
            status = "Belum ada akun. Tambahkan akun dulu."
            return
        }
        startLogin(data)
    }

    fun refreshRemote() {
        if (refreshing || busy) return
        refreshing = true
        scope.launch {
            val portals = withContext(Dispatchers.IO) { Api.fetchPortals() }
            val config = withContext(Dispatchers.IO) { Api.fetchConfig() }
            if (portals != null) {
                cache.savePortals(portals)
            }
            if (config != null) {
                remote = config
                cache.saveConfig(config)
            }
            refreshNote = if (portals == null && config == null)
                "Tidak bisa menghubungi server. Memakai data yang tersimpan."
            else
                "Data berhasil diperbarui."
            if (ReportSettings.isEnabled(context) && (portals != null || config != null)) {
                Reporter.flush(context)
            }
            refreshing = false
        }
    }

    LaunchedEffect(Unit) {
        if (!autoLogin) refreshRemote()
    }

    LaunchedEffect(autoLogin) {
        if (autoLogin) {
            onAutoLoginHandled()
            screen = Screen.HOME
            PortalMonitor.dismissNotification(context)
            requestLogin()
        }
    }

    when (screen) {
        Screen.HOME -> HomeScreen(
            data = data,
            loadFailed = loadFailed,
            busy = busy,
            status = status,
            statusTone = statusTone,
            statusAction = statusAction,
            announcement = r?.message.orEmpty(),
            updateText = updateText,
            onUpdate = { openUpdate() },
            onStatusAction = {
                when (statusAction) {
                    StatusAction.PORTAL -> failedHost?.let {
                        manualHost = it
                        screen = Screen.MANUAL
                    }

                    StatusAction.WIFI ->
                        context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))

                    StatusAction.NONE -> {}
                }
            },
            onLogin = { requestLogin() },
            onSelect = { id -> persist(data.copy(activeAccountId = id)) },
            onEdit = { id -> runProtected(PendingAuth.Edit(id)) },
            onDelete = { id -> runProtected(PendingAuth.Delete(id)) },
            onAdd = { screen = Screen.ADD },
            onImport = {
                importLauncher.launch(arrayOf("application/json", "*/*"))
            },
            onSettings = {
                screen = Screen.SETTINGS
            }
        )

        Screen.ADD -> {
            BackHandler { screen = Screen.HOME }
            AddAccountScreen(
                existingData = data,
                onSave = { account, host ->
                    persist(data.withAccount(account, host))
                    if (!hasPin) {
                        pinSetupDismissible = false
                        showPinSetup = true
                    } else {
                        screen = Screen.HOME
                    }
                },
                onBack = { screen = Screen.HOME }
            )
        }

        Screen.EDIT -> {
            BackHandler {
                editingAccountId = null
                screen = Screen.HOME
            }
            val target = data.accounts.firstOrNull { it.id == editingAccountId }
            if (target == null) {
                editingAccountId = null
                screen = Screen.HOME
            } else {
                EditAccountScreen(
                    account = target,
                    initialHosts = data.portals.filter { it.accountId == target.id }.map { it.host },
                    existingData = data,
                    onSave = { name, username, password, hosts ->
                        data.withUpdatedAccount(target.id, name, username, password, hosts)?.let {
                            persist(it)
                        }
                        editingAccountId = null
                        screen = Screen.HOME
                    },
                    onBack = {
                        editingAccountId = null
                        screen = Screen.HOME
                    }
                )
            }
        }

        Screen.SETTINGS -> {
            BackHandler { screen = Screen.HOME }
            SettingsScreen(
                appVersion = appName,
                latestVersion = r?.latestVersion,
                updateAvailable = updateAvailable,
                refreshing = refreshing,
                refreshNote = refreshNote,
                portalNotifyEnabled = portalNotifyEnabled,
                onTogglePortalNotify = { enable ->
                    if (enable) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            !PortalMonitor.hasRuntimeNotificationPermission(context)
                        ) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else if (!PortalMonitor.hasNotificationPermission(context)) {
                            portalNotifyEnabled = false
                            Toast.makeText(
                                context,
                                "Notifikasi Coneckin dimatikan di pengaturan HP. Aktifkan dulu untuk melanjutkan.",
                                Toast.LENGTH_LONG
                            ).show()
                            PortalMonitor.openNotificationSettings(context)
                        } else {
                            val registered = PortalMonitor.setEnabled(context, true)
                            portalNotifyEnabled = registered
                            if (!registered) {
                                Toast.makeText(
                                    context,
                                    "Gagal mendaftarkan pemantauan portal. Coba lagi nanti.",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    } else {
                        PortalMonitor.setEnabled(context, false)
                        portalNotifyEnabled = false
                    }
                },
                onTestPortalNotify = {
                    if (data.accounts.isEmpty()) {
                        Toast.makeText(
                            context,
                            "Tambahkan akun dulu untuk menguji notifikasi.",
                            Toast.LENGTH_SHORT
                        ).show()
                    } else if (!PortalMonitor.showTestNotification(context, data)) {
                        Toast.makeText(
                            context,
                            "Notifikasi Coneckin belum aktif di pengaturan HP.",
                            Toast.LENGTH_SHORT
                        ).show()
                        PortalMonitor.openNotificationSettings(context)
                    }
                },
                reportEnabled = reportEnabled,
                onToggleReport = { enable ->
                    ReportSettings.setEnabled(context, enable)
                    reportEnabled = enable
                    if (!enable) scope.launch { Reporter.clearPending(context) }
                },
                onTestReport = {
                    scope.launch {
                        Reporter.enqueue(context, "uji.hotspot", "OTHER")
                        Reporter.flush(context)
                    }
                },
                hasPin = hasPin,
                onSetupPin = {
                    if (hasPin) {
                        runProtected(PendingAuth.ChangePin)
                    } else {
                        pinSetupDismissible = true
                        showPinSetup = true
                    }
                },
                onRefresh = { refreshRemote() },
                onUpdate = { openUpdate() },
                onWifiSettings = {
                    context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                },
                onExport = {
                    if (data.accounts.isEmpty()) {
                        Toast.makeText(context, "Belum ada akun untuk diekspor", Toast.LENGTH_SHORT)
                            .show()
                    } else {
                        runProtected(PendingAuth.Export)
                    }
                },
                onImport = {
                    importLauncher.launch(arrayOf("application/json", "*/*"))
                },
                onBack = { screen = Screen.HOME }
            )
        }

        Screen.MANUAL -> ManualLoginScreen(
            host = manualHost,
            onClose = { screen = Screen.HOME }
        )
    }

    // Konfirmasi portal baru
    unknownHost?.let { host ->
        AlertDialog(
            onDismissRequest = { unknownHost = null },
            title = { Text("Portal baru terdeteksi") },
            text = {
                Column {
                    Text(
                        "Jaringan ini memakai halaman login \"$host\". " +
                                "Username dan password akan dikirim ke alamat tersebut. " +
                                "Lanjutkan hanya jika Anda mempercayai jaringan ini."
                    )
                    Spacer(Modifier.height(8.dp))
                    data.accounts.forEach { account ->
                        TextButton(onClick = {
                            val newData = data.copy(
                                portals = data.portals + Portal(host, account.id),
                                activeAccountId = account.id
                            )
                            persist(newData)
                            unknownHost = null
                            startLogin(newData)
                        }) { Text("Pakai ${account.name}") }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { unknownHost = null }) { Text("Batal") }
            }
        )
    }

    // Dialog kata sandi enkripsi saat ekspor cadangan
    if (showExportPassphrase) {
        BackupExportPassphraseDialog(
            data = data,
            onDismiss = { showExportPassphrase = false },
            onEncrypted = { encryptedJson, count ->
                showExportPassphrase = false
                pendingExportCiphertext = encryptedJson
                pendingExportCount = count
                val dateStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                exportLauncher.launch("coneckin_backup_$dateStr.json")
            }
        )
    }

    // Dialog dekripsi saat mengimpor file cadangan terenkripsi
    pendingEncryptedBackup?.let { encryptedRaw ->
        BackupImportPassphraseDialog(
            encryptedRaw = encryptedRaw,
            onDismiss = { pendingEncryptedBackup = null },
            onDecrypted = { imported ->
                pendingEncryptedBackup = null
                if (imported.accounts.isEmpty() || imported.validImportedHosts().isEmpty()) {
                    Toast.makeText(
                        context,
                        "File tidak mengandung akun atau alamat portal yang valid.",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    pendingImportIsPlaintext = false
                    pendingImport = imported
                }
            },
            onInvalidFile = {
                pendingEncryptedBackup = null
                Toast.makeText(context, "File cadangan tidak valid atau rusak.", Toast.LENGTH_SHORT)
                    .show()
            }
        )
    }

    // Konfirmasi impor akun (menampilkan domain portal & peringatan format plaintext lama)
    pendingImport?.let { imported ->
        val importHosts = remember(imported) { imported.validImportedHosts() }
        AlertDialog(
            onDismissRequest = {
                pendingImport = null
                pendingImportIsPlaintext = false
            },
            title = { Text("Impor akun") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "File berisi ${imported.accounts.size} akun. " +
                                "Akun yang sudah ada atau tidak valid akan dilewati."
                    )
                    if (importHosts.isNotEmpty()) {
                        Text(
                            "Domain portal yang akan dipercaya: ${importHosts.joinToString(", ")}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (pendingImportIsPlaintext) {
                        Text(
                            "Peringatan: File cadangan ini berformat lama (tidak terenkripsi). " +
                                    "Lanjutkan hanya jika Anda mempercayai sumber file dan domain portal di atas.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val (merged, addedCount) = data.mergeImported(imported)
                    persist(merged)
                    pendingImport = null
                    pendingImportIsPlaintext = false
                    Toast.makeText(
                        context,
                        "$addedCount akun baru ditambahkan",
                        Toast.LENGTH_SHORT
                    ).show()
                    if (addedCount > 0 && !hasPin) {
                        pinSetupDismissible = false
                        showPinSetup = true
                    }
                }) { Text("Impor") }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingImport = null
                    pendingImportIsPlaintext = false
                }) { Text("Batal") }
            }
        )
    }

    // Fungsi setelah verifikasi berhasil
    fun handleAuthSuccess() {
        val action = pendingAuth ?: return
        pendingAuth = null
        sessionVerified = true
        executeAction(action)
    }

    // Dialog verifikasi PIN / sidik jari
    pendingAuth?.let { action ->
        val authTitle = when (action) {
            PendingAuth.Export -> "Verifikasi untuk mengekspor akun"
            is PendingAuth.Delete -> "Verifikasi untuk menghapus akun"
            PendingAuth.ChangePin -> "Verifikasi untuk mengubah PIN"
            is PendingAuth.Edit -> "Verifikasi untuk mengubah akun"
        }
        PinVerifyDialog(
            onSuccess = { handleAuthSuccess() },
            onDismiss = { pendingAuth = null },
            onBiometric = if (deviceSecure) {
                {
                    AppLock.authenticate(
                        context = context,
                        title = authTitle,
                        onSuccess = { handleAuthSuccess() },
                        onFailure = { msg ->
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    )
                }
            } else null,
            onForgotPin = {
                val secureNow = AppLock.isDeviceSecure(context)
                deviceSecure = secureNow
                if (secureNow) {
                    AppLock.authenticate(
                        context = context,
                        title = "Verifikasi untuk mengatur ulang PIN",
                        onSuccess = {
                            pendingAuth = null
                            pinSetupDismissible = true
                            showPinSetup = true
                        },
                        onFailure = { msg ->
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    )
                } else {
                    showDeviceLockRequired = true
                }
            }
        )
    }

    // Rekomendasi mengaktifkan kunci layar HP sebelum mengatur ulang PIN
    if (showDeviceLockRequired) {
        AlertDialog(
            onDismissRequest = { showDeviceLockRequired = false },
            title = { Text("Aktifkan kunci layar HP dulu") },
            text = {
                Text(
                    "HP ini belum memiliki kunci layar. Agar PIN bisa diatur ulang dengan aman " +
                            "tanpa menghapus akun WiFi Anda, tambahkan PIN, pola, kata sandi, " +
                            "atau sidik jari di pengaturan HP terlebih dahulu."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showDeviceLockRequired = false
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                    }.onFailure {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_SETTINGS))
                        }
                    }
                }) { Text("Buka Pengaturan") }
            },
            dismissButton = {
                TextButton(onClick = { showDeviceLockRequired = false }) { Text("Tutup") }
            }
        )
    }

    // Dialog buat / ubah PIN keamanan
    if (showPinSetup) {
        PinSetupDialog(
            canDismiss = pinSetupDismissible,
            onDismiss = { showPinSetup = false },
            onDone = { pin ->
                val isUpdate = hasPin
                AppPin.setPin(context, pin)
                hasPin = true
                sessionVerified = true
                showPinSetup = false
                if (!pinSetupDismissible) screen = Screen.HOME
                Toast.makeText(
                    context,
                    if (isUpdate) "PIN keamanan diperbarui" else "PIN keamanan berhasil dibuat",
                    Toast.LENGTH_SHORT
                ).show()
            }
        )
    }

    // Dialog pembaruan aplikasi langsung di dalam aplikasi (in-app update)
    if (updateState !is UpdateUiState.Idle) {
        InAppUpdateDialog(
            state = updateState,
            onCancelDownload = {
                updateJob?.cancel()
                updateJob = null
                AppUpdater.cleanupOldUpdates(context)
                updateState = UpdateUiState.Idle
            },
            onOpenPermissionSettings = {
                AppUpdater.openInstallPermissionSettings(context)
            },
            onInstall = { apkFile ->
                if (!AppUpdater.canInstallPackages(context)) {
                    updateState = UpdateUiState.NeedPermission(apkFile)
                } else if (!apkFile.exists()) {
                    updateState = UpdateUiState.Failed("Berkas APK tidak ditemukan. Silakan unduh ulang.")
                } else if (!AppUpdater.launchInstaller(context, apkFile)) {
                    updateState = UpdateUiState.Failed("Tidak dapat membuka pemasang aplikasi Android.")
                }
            },
            onRetry = { startInAppUpdate() },
            onDismiss = {
                AppUpdater.cleanupOldUpdates(context)
                updateState = UpdateUiState.Idle
            }
        )
    }
}

@Composable
private fun InAppUpdateDialog(
    state: UpdateUiState,
    onCancelDownload: () -> Unit,
    onOpenPermissionSettings: () -> Unit,
    onInstall: (java.io.File) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit
) {
    when (state) {
        UpdateUiState.Idle -> Unit

        is UpdateUiState.Downloading -> {
            val fraction = downloadFraction(state.downloadedBytes, state.totalBytes)
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Mengunduh pembaruan") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (fraction != null) {
                            LinearProgressIndicator(
                                progress = { fraction },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        Text(
                            formatDownloadProgress(state.downloadedBytes, state.totalBytes),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = onCancelDownload) { Text("Batal") }
                }
            )
        }

        is UpdateUiState.NeedPermission -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Izinkan pemasangan aplikasi") },
                text = {
                    Text(
                        "Android memerlukan izin satu kali untuk memasang pembaruan dari Coneckin. " +
                                "Aktifkan \"Izinkan dari sumber ini\" di pengaturan, lalu kembali ke aplikasi."
                    )
                },
                confirmButton = {
                    TextButton(onClick = onOpenPermissionSettings) { Text("Buka Pengaturan") }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text("Batal") }
                }
            )
        }

        is UpdateUiState.ReadyToInstall -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Pembaruan siap dipasang") },
                text = {
                    Text(
                        "Berkas pembaruan sudah selesai diunduh dan tanda tangannya terverifikasi. " +
                                "Ketuk Pasang Sekarang, lalu konfirmasi Update pada dialog sistem Android."
                    )
                },
                confirmButton = {
                    TextButton(onClick = { onInstall(state.apkFile) }) { Text("Pasang Sekarang") }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text("Tutup") }
                }
            )
        }

        is UpdateUiState.Failed -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Pembaruan gagal") },
                text = { Text(state.message) },
                confirmButton = {
                    TextButton(onClick = onRetry) { Text("Coba Lagi") }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text("Tutup") }
                }
            )
        }
    }
}

@Composable
private fun InfoBanner(
    text: String,
    actionLabel: String? = null,
    onAction: () -> Unit = {}
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            if (actionLabel != null) {
                TextButton(onClick = onAction) { Text(actionLabel) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    data: AppData,
    loadFailed: Boolean,
    busy: Boolean,
    status: String,
    statusTone: StatusTone,
    statusAction: StatusAction,
    announcement: String,
    updateText: String?,
    onUpdate: () -> Unit,
    onStatusAction: () -> Unit,
    onLogin: () -> Unit,
    onSelect: (String) -> Unit,
    onEdit: (String) -> Unit,
    onDelete: (String) -> Unit,
    onAdd: () -> Unit,
    onImport: () -> Unit,
    onSettings: () -> Unit
) {
    var pendingDelete by remember { mutableStateOf<Account?>(null) }
    val active = data.activeAccount()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Coneckin", fontWeight = FontWeight.SemiBold) },
                actions = {
                    IconButton(onClick = onSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "Pengaturan")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (loadFailed) {
                item {
                    InfoBanner(
                        "Data akun tersimpan tidak dapat didekripsi (misalnya karena kunci perangkat berubah). " +
                                "Pulihkan dari file cadangan atau tambahkan akun kembali.",
                        "Impor cadangan",
                        onImport
                    )
                }
            }
            if (updateText != null) {
                item { InfoBanner(updateText, "Unduh pembaruan", onUpdate) }
            }
            if (announcement.isNotBlank()) {
                item { InfoBanner(announcement) }
            }

            if (active == null) {
                item { EmptyState(onAdd = onAdd, onImport = onImport) }
            } else {
                item { LoginSection(active, busy, onLogin) }
            }

            if (busy || status.isNotEmpty()) {
                item { StatusPanel(busy, status, statusTone, statusAction, onStatusAction) }
            }

            if (data.accounts.isNotEmpty()) {
                item {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Akun tersimpan",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onAdd, enabled = !busy) { Text("Tambah") }
                    }
                }
                items(data.accounts, key = { it.id }) { account ->
                    AccountItem(
                        account = account,
                        selected = account.id == active?.id,
                        enabled = !busy,
                        onSelect = { onSelect(account.id) },
                        onEdit = { onEdit(account.id) },
                        onDelete = { pendingDelete = account }
                    )
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }

    pendingDelete?.let { account ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Hapus akun?") },
            text = { Text("Akun \"${account.name}\" dan portalnya akan dihapus dari HP ini.") },
            confirmButton = {
                TextButton(onClick = {
                    onDelete(account.id)
                    pendingDelete = null
                }) { Text("Hapus") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Batal") }
            }
        )
    }
}

@Composable
private fun LoginSection(active: Account, busy: Boolean, onLogin: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Button(
            onClick = onLogin,
            enabled = !busy,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(72.dp)
        ) {
            Text(
                if (busy) "Memproses..." else "Login WiFi",
                style = MaterialTheme.typography.titleLarge
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Masuk sebagai ${active.name}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun StatusPanel(
    busy: Boolean,
    status: String,
    tone: StatusTone,
    action: StatusAction,
    onAction: () -> Unit
) {
    val bgColor = when {
        busy -> MaterialTheme.colorScheme.surfaceVariant
        tone == StatusTone.ERROR -> MaterialTheme.colorScheme.errorContainer
        tone == StatusTone.SUCCESS -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = when {
        busy -> MaterialTheme.colorScheme.onSurfaceVariant
        tone == StatusTone.ERROR -> MaterialTheme.colorScheme.onErrorContainer
        tone == StatusTone.SUCCESS -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = bgColor,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp)) {
            if (busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
            }
            Text(status, style = MaterialTheme.typography.bodyMedium, color = contentColor)
            if (!busy) {
                when (action) {
                    StatusAction.PORTAL ->
                        TextButton(onClick = onAction) { Text("Buka halaman portal") }

                    StatusAction.WIFI ->
                        TextButton(onClick = onAction) { Text("Buka pengaturan WiFi") }

                    StatusAction.NONE -> {}
                }
            }
        }
    }
}

@Composable
private fun EmptyState(onAdd: () -> Unit, onImport: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 56.dp, bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(64.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(R.drawable.ic_tile_wifi),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(30.dp)
                )
            }
        }
        Spacer(Modifier.height(20.dp))
        Text("Belum ada akun", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            "Simpan akun WiFi kampus sekali, lalu login kapan saja dengan satu ketukan.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = onAdd,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.height(48.dp)
        ) { Text("Tambah akun") }
        Spacer(Modifier.height(4.dp))
        TextButton(onClick = onImport) { Text("Impor dari cadangan") }
    }
}

@Composable
private fun AccountItem(
    account: Account,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    OutlinedCard(
        onClick = onSelect,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(
            if (selected) 2.dp else 1.dp,
            if (selected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(selected = selected, onClick = onSelect, enabled = enabled)
            Column(Modifier.weight(1f)) {
                Text(account.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    account.username,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onEdit, enabled = enabled) {
                Icon(Icons.Default.Edit, contentDescription = "Ubah akun")
            }
            IconButton(onClick = onDelete, enabled = enabled) {
                Icon(Icons.Default.Delete, contentDescription = "Hapus akun")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    portalNotifyEnabled: Boolean,
    onTogglePortalNotify: (Boolean) -> Unit,
    onTestPortalNotify: () -> Unit,
    reportEnabled: Boolean,
    onToggleReport: (Boolean) -> Unit,
    onTestReport: () -> Unit,
    hasPin: Boolean,
    appVersion: String,
    latestVersion: String?,
    updateAvailable: Boolean,
    refreshing: Boolean,
    refreshNote: String,
    onSetupPin: () -> Unit,
    onRefresh: () -> Unit,
    onUpdate: () -> Unit,
    onWifiSettings: () -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onBack: () -> Unit
) {
    var showSample by remember { mutableStateOf(false) }
    var testSent by remember { mutableStateOf(false) }
    val isDevBuild = appVersion.endsWith("-dev")

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Pengaturan") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Kembali")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedCard(
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "PIN keamanan",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            "Melindungi ubah, hapus, dan ekspor akun.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = onSetupPin) {
                        Text(if (hasPin) "Ubah PIN" else "Buat PIN")
                    }
                }
            }

            OutlinedCard(
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Notifikasi portal otomatis",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                "Tampilkan notifikasi login cepat saat terhubung ke WiFi kampus yang butuh login.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = portalNotifyEnabled,
                            onCheckedChange = onTogglePortalNotify
                        )
                    }
                    if (portalNotifyEnabled) {
                        TextButton(onClick = onTestPortalNotify) {
                            Text("Uji notifikasi")
                        }
                    }
                }
            }

            OutlinedCard(
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Bantu perbaiki aplikasi",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                "Kirim catatan otomatis jika login gagal, tanpa data pribadi.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(checked = reportEnabled, onCheckedChange = onToggleReport)
                    }
                    TextButton(onClick = { showSample = true }) {
                        Text("Lihat contoh data")
                    }
                    if (reportEnabled && isDevBuild) {
                        TextButton(onClick = {
                            testSent = true
                            onTestReport()
                        }) { Text("Kirim laporan uji (debug)") }
                        if (testSent) {
                            Text(
                                "Laporan uji terkirim.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            OutlinedCard(
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("Pembaruan aplikasi", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Versi saat ini: ${appVersion.ifEmpty { "-" }}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        "Versi terbaru: ${latestVersion ?: "Belum dicek"}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (refreshNote.isNotEmpty()) {
                        Text(
                            refreshNote,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row {
                        TextButton(onClick = onRefresh, enabled = !refreshing) {
                            Text(if (refreshing) "Memeriksa..." else "Cek pembaruan")
                        }
                        if (updateAvailable) {
                            TextButton(onClick = onUpdate) { Text("Unduh") }
                        }
                    }
                }
            }

            OutlinedCard(
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("Pindah perangkat", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Simpan akun ke file cadangan terenkripsi (AES-256 GCM) untuk dipakai di HP lain.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row {
                        TextButton(onClick = onExport) { Text("Ekspor") }
                        TextButton(onClick = onImport) { Text("Impor") }
                    }
                }
            }

            OutlinedCard(
                onClick = onWifiSettings,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("Pengaturan WiFi", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Pilih jaringan WiFi di pengaturan HP.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Text(
                "Username dan password disimpan terenkripsi di HP ini dan tidak pernah dikirim ke server Coneckin. Saat login, kredensial hanya dikirim ke portal WiFi yang Anda daftarkan.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(16.dp))
        }
    }

    if (showSample) {
        AlertDialog(
            onDismissRequest = { showSample = false },
            title = { Text("Contoh data yang dikirim") },
            text = {
                Column {
                    Text(
                        "host: portal.kampus.ac.id\n" +
                                "code: NO_USER_FIELD\n" +
                                "androidSdk: 34\n" +
                                "appVersion: 1.0.25\n" +
                                "appCode: 25\n" +
                                "manufacturer: samsung"
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Username, password, dan nama WiFi tidak ikut dikirim. Laporan hanya berisi jenis kendala dan tipe HP, lalu dihapus otomatis setelah 90 hari.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showSample = false }) { Text("Tutup") }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddAccountScreen(
    existingData: AppData,
    onSave: (Account, String) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var name by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var host by rememberSaveable { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val fieldShape = RoundedCornerShape(14.dp)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Kembali")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedTextField(
                value = host,
                onValueChange = { host = it },
                label = { Text("Alamat login WiFi") },
                placeholder = { Text("Contoh: portal.kampus.ac.id") },
                supportingText = {
                    Text("Masukkan host portal atau tempel link halaman login WiFi.")
                },
                singleLine = true,
                shape = fieldShape,
                modifier = Modifier.fillMaxWidth()
            )
            TextButton(
                onClick = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, GUIDE_URL.toUri()))
                    }
                },
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
            ) {
                Text("Cara melihat alamat login WiFi →")
            }
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Nama akun") },
                supportingText = { Text("Contoh: WiFi Gedung Kuliah") },
                singleLine = true,
                shape = fieldShape,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = username,
                onValueChange = { username = it },
                label = { Text("Username") },
                singleLine = true,
                shape = fieldShape,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("Password") },
                singleLine = true,
                visualTransformation = if (showPassword)
                    VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    PasswordToggleButton(
                        visible = showPassword,
                        onToggle = { showPassword = !showPassword }
                    )
                },
                shape = fieldShape,
                modifier = Modifier.fillMaxWidth()
            )

            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error)
            }

            Button(
                onClick = {
                    when (val check = checkAccountInput(name, username, password, host)) {
                        InputCheck.MissingFields ->
                            error = "Nama, username, dan password wajib diisi."

                        InputCheck.InvalidHost ->
                            error = "Isi alamat login WiFi yang valid."

                        is InputCheck.Valid -> {
                            val conflict = existingData.findAccountConflict(
                                name = check.name,
                                username = check.username,
                                password = check.password,
                                hosts = listOf(check.host)
                            )
                            if (conflict != null) {
                                error = conflict.toErrorMessage()
                            } else {
                                onSave(
                                    Account(
                                        id = UUID.randomUUID().toString(),
                                        name = check.name,
                                        username = check.username,
                                        password = check.password
                                    ),
                                    check.host
                                )
                            }
                        }
                    }
                },
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
            ) { Text("Simpan") }

            Spacer(Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditAccountScreen(
    account: Account,
    initialHosts: List<String>,
    existingData: AppData,
    onSave: (name: String, username: String, password: String, hosts: List<String>) -> Unit,
    onBack: () -> Unit
) {
    var name by rememberSaveable(account.id) { mutableStateOf(account.name) }
    var username by rememberSaveable(account.id) { mutableStateOf(account.username) }
    var password by remember(account.id) { mutableStateOf(account.password) }
    var hostsText by rememberSaveable(account.id) {
        mutableStateOf(initialHosts.joinToString(", "))
    }
    var showPassword by remember(account.id) { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val fieldShape = RoundedCornerShape(14.dp)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Ubah akun") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Kembali")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedTextField(
                value = hostsText,
                onValueChange = { hostsText = it },
                label = { Text("Alamat login WiFi") },
                supportingText = {
                    Text("Pisahkan dengan koma jika dipakai di lebih dari satu jaringan.")
                },
                singleLine = true,
                shape = fieldShape,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Nama akun") },
                supportingText = { Text("Nama bebas untuk membedakan akun") },
                singleLine = true,
                shape = fieldShape,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = username,
                onValueChange = { username = it },
                label = { Text("Username") },
                singleLine = true,
                shape = fieldShape,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("Password") },
                singleLine = true,
                visualTransformation = if (showPassword)
                    VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    PasswordToggleButton(
                        visible = showPassword,
                        onToggle = { showPassword = !showPassword }
                    )
                },
                shape = fieldShape,
                modifier = Modifier.fillMaxWidth()
            )

            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error)
            }

            Button(
                onClick = {
                    when (val check = checkEditAccountInput(name, username, password, hostsText)) {
                        EditInputCheck.MissingFields ->
                            error = "Nama, username, dan password wajib diisi."

                        EditInputCheck.InvalidHost ->
                            error = "Isi minimal satu alamat portal yang valid."

                        is EditInputCheck.Valid -> {
                            val conflict = existingData.findAccountConflict(
                                name = check.name,
                                username = check.username,
                                password = check.password,
                                hosts = check.hosts,
                                excludeAccountId = account.id
                            )
                            if (conflict != null) {
                                error = conflict.toErrorMessage()
                            } else {
                                onSave(
                                    check.name,
                                    check.username,
                                    check.password,
                                    check.hosts
                                )
                            }
                        }
                    }
                },
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
            ) { Text("Simpan perubahan") }

            Spacer(Modifier.height(16.dp))
        }
    }
}


@Composable
fun PinSetupDialog(
    canDismiss: Boolean = false,
    onDismiss: () -> Unit = {},
    onDone: (String) -> Unit
) {
    var pin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val fieldShape = RoundedCornerShape(14.dp)

    AlertDialog(
        onDismissRequest = { if (canDismiss) onDismiss() },
        title = { Text("PIN Keamanan") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Gunakan PIN 4–6 digit untuk melindungi perubahan, penghapusan, dan ekspor akun."
                )
                OutlinedTextField(
                    value = pin,
                    onValueChange = { newValue ->
                        val digits = newValue.filter { it.isDigit() }
                        if (digits.length <= 6) { pin = digits; error = "" }
                    },
                    label = { Text("PIN (4–6 digit)") },
                    isError = error.isNotEmpty(),
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    shape = fieldShape,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = confirmPin,
                    onValueChange = { newValue ->
                        val digits = newValue.filter { it.isDigit() }
                        if (digits.length <= 6) { confirmPin = digits; error = "" }
                    },
                    label = { Text("Konfirmasi PIN") },
                    isError = error.isNotEmpty(),
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    shape = fieldShape,
                    modifier = Modifier.fillMaxWidth()
                )
                if (error.isNotEmpty()) {
                    Text(error, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                when {
                    pin.isEmpty() -> error = "PIN tidak boleh kosong"
                    pin.length < 4 -> error = "PIN minimal 4 digit"
                    confirmPin.isEmpty() -> error = "Konfirmasi PIN tidak boleh kosong"
                    pin != confirmPin -> error = "PIN tidak cocok"
                    else -> onDone(pin)
                }
            }) { Text("Simpan") }
        },
        dismissButton = {
            if (canDismiss) {
                TextButton(onClick = onDismiss) { Text("Batal") }
            }
        }
    )
}

@Composable
fun PinVerifyDialog(
    onSuccess: () -> Unit,
    onDismiss: () -> Unit,
    onBiometric: (() -> Unit)?,
    onForgotPin: () -> Unit
) {
    val context = LocalContext.current
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var lockSeconds by remember { mutableIntStateOf(AppPin.remainingLockSeconds(context)) }
    val fieldShape = RoundedCornerShape(14.dp)

    LaunchedEffect(lockSeconds) {
        if (lockSeconds > 0) {
            delay(1000)
            lockSeconds = AppPin.remainingLockSeconds(context)
            if (lockSeconds == 0) error = ""
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Verifikasi Keamanan") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Masukkan PIN untuk melanjutkan.")
                OutlinedTextField(
                    value = pin,
                    onValueChange = { newValue ->
                        val digits = newValue.filter { it.isDigit() }
                        if (digits.length <= 6) { pin = digits; error = "" }
                    },
                    label = { Text("PIN") },
                    enabled = lockSeconds == 0,
                    isError = error.isNotEmpty() || lockSeconds > 0,
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    shape = fieldShape,
                    modifier = Modifier.fillMaxWidth()
                )
                if (lockSeconds > 0) {
                    Text(
                        "Terlalu banyak percobaan salah. Coba lagi dalam $lockSeconds detik.",
                        color = MaterialTheme.colorScheme.error
                    )
                } else if (error.isNotEmpty()) {
                    Text(error, color = MaterialTheme.colorScheme.error)
                }
                if (onBiometric != null) {
                    TextButton(onClick = onBiometric) {
                        Text("Gunakan kunci layar / sidik jari")
                    }
                }
                TextButton(onClick = onForgotPin) {
                    Text("Lupa PIN?")
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = lockSeconds == 0,
                onClick = {
                    when {
                        pin.isEmpty() -> error = "PIN tidak boleh kosong"
                        pin.length < 4 -> error = "PIN minimal 4 digit"
                        else -> when (val result = AppPin.verifyPin(context, pin)) {
                            PinCheck.Success -> onSuccess()
                            PinCheck.WrongPin -> {
                                error = "PIN salah"
                                pin = ""
                            }
                            is PinCheck.Locked -> {
                                lockSeconds = result.remainingSeconds
                                pin = ""
                                error = ""
                            }
                        }
                    }
                }
            ) { Text("Verifikasi") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Batal") }
        }
    )
}


@Composable
private fun BackupExportPassphraseDialog(
    data: AppData,
    onDismiss: () -> Unit,
    onEncrypted: (encryptedJson: String, accountCount: Int) -> Unit
) {
    val scope = rememberCoroutineScope()
    var passphrase by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var showPassphrase by remember { mutableStateOf(false) }
    var showConfirm by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var encrypting by remember { mutableStateOf(false) }
    val fieldShape = RoundedCornerShape(14.dp)

    AlertDialog(
        onDismissRequest = { if (!encrypting) onDismiss() },
        title = { Text("Kata sandi cadangan") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "File cadangan akan dienkripsi dengan AES-256 GCM. " +
                            "Ingat kata sandi ini untuk memulihkan akun di perangkat lain."
                )
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it; error = "" },
                    label = { Text("Kata sandi (min. ${BackupCrypto.MIN_PASSPHRASE_LENGTH} karakter)") },
                    enabled = !encrypting,
                    isError = error.isNotEmpty(),
                    singleLine = true,
                    visualTransformation = if (showPassphrase) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        PasswordToggleButton(showPassphrase) { showPassphrase = !showPassphrase }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    shape = fieldShape,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = confirm,
                    onValueChange = { confirm = it; error = "" },
                    label = { Text("Konfirmasi kata sandi") },
                    enabled = !encrypting,
                    isError = error.isNotEmpty(),
                    singleLine = true,
                    visualTransformation = if (showConfirm) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        PasswordToggleButton(showConfirm) { showConfirm = !showConfirm }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    shape = fieldShape,
                    modifier = Modifier.fillMaxWidth()
                )
                if (encrypting) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                if (error.isNotEmpty()) {
                    Text(error, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !encrypting,
                onClick = {
                    when (BackupCrypto.checkPassphrase(passphrase, confirm)) {
                        BackupPassphraseCheck.Empty -> error = "Kata sandi tidak boleh kosong"
                        BackupPassphraseCheck.TooShort ->
                            error = "Kata sandi minimal ${BackupCrypto.MIN_PASSPHRASE_LENGTH} karakter"
                        BackupPassphraseCheck.Mismatch -> error = "Kata sandi tidak cocok"
                        BackupPassphraseCheck.Valid -> {
                            val inputPass = passphrase
                            val snapshot = data
                            encrypting = true
                            error = ""
                            scope.launch {
                                try {
                                    val encryptedJson = withContext(Dispatchers.Default) {
                                        BackupCrypto.encrypt(snapshot, inputPass)
                                    }
                                    onEncrypted(encryptedJson, snapshot.accounts.size)
                                } catch (e: Exception) {
                                    encrypting = false
                                    error = "Gagal mengenkripsi cadangan."
                                }
                            }
                        }
                    }
                }
            ) { Text("Lanjut") }
        },
        dismissButton = {
            TextButton(enabled = !encrypting, onClick = onDismiss) { Text("Batal") }
        }
    )
}

@Composable
private fun BackupImportPassphraseDialog(
    encryptedRaw: String,
    onDismiss: () -> Unit,
    onDecrypted: (AppData) -> Unit,
    onInvalidFile: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var passphrase by remember { mutableStateOf("") }
    var showPassphrase by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var decrypting by remember { mutableStateOf(false) }
    val fieldShape = RoundedCornerShape(14.dp)

    AlertDialog(
        onDismissRequest = { if (!decrypting) onDismiss() },
        title = { Text("Buka file cadangan") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "File cadangan ini terenkripsi. Masukkan kata sandi yang digunakan saat mengekspor."
                )
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it; error = "" },
                    label = { Text("Kata sandi cadangan") },
                    enabled = !decrypting,
                    isError = error.isNotEmpty(),
                    singleLine = true,
                    visualTransformation = if (showPassphrase) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        PasswordToggleButton(showPassphrase) { showPassphrase = !showPassphrase }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    shape = fieldShape,
                    modifier = Modifier.fillMaxWidth()
                )
                if (decrypting) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                if (error.isNotEmpty()) {
                    Text(error, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !decrypting,
                onClick = {
                    if (passphrase.isEmpty()) {
                        error = "Kata sandi tidak boleh kosong"
                        return@TextButton
                    }
                    val input = passphrase
                    decrypting = true
                    error = ""
                    scope.launch {
                        val result = withContext(Dispatchers.Default) {
                            BackupCrypto.decrypt(encryptedRaw, input)
                        }
                        when (result) {
                            is BackupDecryptResult.Success -> onDecrypted(result.data)
                            BackupDecryptResult.WrongPassphrase -> {
                                decrypting = false
                                passphrase = ""
                                error = "Kata sandi cadangan salah."
                            }
                            BackupDecryptResult.InvalidFormat -> onInvalidFile()
                        }
                    }
                }
            ) { Text("Buka") }
        },
        dismissButton = {
            TextButton(enabled = !decrypting, onClick = onDismiss) { Text("Batal") }
        }
    )
}

@Composable
private fun PasswordToggleButton(visible: Boolean, onToggle: () -> Unit) {
    IconButton(onClick = onToggle) {
        Icon(
            painter = painterResource(
                if (visible) R.drawable.ic_visibility_off else R.drawable.ic_visibility
            ),
            contentDescription = if (visible) "Sembunyikan password" else "Tampilkan password"
        )
    }
}

private fun AccountConflict.toErrorMessage(): String = when (this) {
    AccountConflict.DuplicateName -> "Nama akun sudah digunakan, pilih nama lain."
    AccountConflict.DuplicateContent -> "Akun dengan isi yang sama sudah ada."
}
