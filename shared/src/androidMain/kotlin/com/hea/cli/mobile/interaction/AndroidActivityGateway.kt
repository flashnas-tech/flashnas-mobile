package com.hea.cli.mobile.interaction

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Construct in Activity.onCreate before STARTED; system dialogs launch only on explicit calls. */
class AndroidActivityGateway(private val activity: ComponentActivity) {
    private val mutex = Mutex()
    private val notificationMutex = Mutex()
    private var notificationPrompt: CompletableDeferred<Boolean>? = null
    private var pendingNotificationSettings: CompletableDeferred<Unit>? = null
    private val notificationSettingsLauncher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        pendingNotificationSettings?.complete(Unit); pendingNotificationSettings = null
    }
    val notificationOffer = kotlinx.coroutines.flow.MutableStateFlow(false)
    fun answerNotificationOffer(enable: Boolean) { notificationPrompt?.complete(enable) }
    private var pendingStorage: CompletableDeferred<Unit>? = null
    private val storageLauncher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        pendingStorage?.complete(Unit); pendingStorage = null
    }
    /** Only called after the user chooses the phone-folder action. */
    suspend fun requestSyncStorage(): Boolean = mutex.withLock { withContext(Dispatchers.Main.immediate) {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            if (!android.os.Environment.isExternalStorageManager()) {
                pendingStorage?.await()
                val result=CompletableDeferred<Unit>();pendingStorage=result
                try { storageLauncher.launch(android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:"+activity.packageName))) }
                catch(e:Exception){pendingStorage=null;result.completeExceptionally(e);throw e}
                result.await()
            }
            android.os.Environment.isExternalStorageManager()
        } else {
            pendingPermission?.await();val result=CompletableDeferred<Unit>();pendingPermission=result
            try { permissionLauncher.launch(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE,android.Manifest.permission.WRITE_EXTERNAL_STORAGE)) }
            catch(e:Exception){pendingPermission=null;result.completeExceptionally(e);throw e}
            result.await()
            androidx.core.content.ContextCompat.checkSelfPermission(activity,android.Manifest.permission.WRITE_EXTERNAL_STORAGE)==android.content.pm.PackageManager.PERMISSION_GRANTED
        }
    }}
    private var pendingPermission: CompletableDeferred<Unit>? = null
    private var pendingDocument: CompletableDeferred<Uri?>? = null
    private var pendingTree: CompletableDeferred<Uri?>? = null
    private var pendingOutput: CompletableDeferred<Uri?>? = null
    private var pendingPicker: CompletableDeferred<Uri?>? = null
    private val pickerLauncher = activity.registerForActivityResult(ActivityResultContracts.PickVisualMedia()) {
        pendingPicker?.complete(it); pendingPicker = null
    }
    private var pendingCapture: CompletableDeferred<Boolean>? = null
    private val captureLauncher = activity.registerForActivityResult(ActivityResultContracts.TakePicture()) {
        pendingCapture?.complete(it); pendingCapture = null
    }
    init {
        activity.lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) {
                val cancelled = kotlinx.coroutines.CancellationException("activity_destroyed")
                notificationPrompt?.cancel(cancelled); notificationPrompt = null
                pendingNotificationSettings?.cancel(cancelled); pendingNotificationSettings = null
                notificationOffer.value = false
                pendingStorage?.cancel(cancelled); pendingStorage=null
                pendingPermission?.cancel(cancelled)
                pendingDocument?.cancel(cancelled)
                pendingPicker?.cancel(cancelled)
                pendingTree?.cancel(cancelled)
                pendingOutput?.cancel(cancelled)
                pendingCapture?.cancel(cancelled)
                // Do not retain deferreds owned by a destroyed Activity. A new
                // Activity must never complete a request belonging to the old
                // Activity after configuration change or process recreation.
                pendingPermission = null
                pendingDocument = null
                pendingPicker = null
                pendingTree = null
                pendingOutput = null
                pendingCapture = null
            }
        })
    }
    private val notificationPreferences by lazy {
        activity.getSharedPreferences("notification-guidance", android.content.Context.MODE_PRIVATE)
    }
    private val permissionLauncher = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        // Seeing the in-app transfer prompt alone is not a system permission request.
        if (android.Manifest.permission.POST_NOTIFICATIONS in result) {
            notificationPreferences.edit().putBoolean("permissionResult", true).apply()
        }
        pendingPermission?.complete(Unit); pendingPermission = null
    }
    private val documentLauncher = activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        pendingDocument?.complete(it); pendingDocument = null
    }
    private val treeLauncher = activity.registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        pendingTree?.complete(it); pendingTree = null
    }
    // MIME is part of CreateDocument's registered contract, so arbitrary export uses ACTION_CREATE_DOCUMENT below.
    private val outputLauncher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        pendingOutput?.complete(if (it.resultCode == android.app.Activity.RESULT_OK) it.data?.data else null); pendingOutput = null
    }
    suspend fun request(capability: AndroidCapability, reselectMedia: Boolean = false): AndroidPermissionState = mutex.withLock {
        withContext(Dispatchers.Main.immediate) {
            val permissions = AndroidPermissions(activity)
            if (!permissions.state(capability).granted ||
                (capability == AndroidCapability.PHOTO_BACKUP && reselectMedia && !permissions.mediaAccess().full)) {
                // Keep an outstanding OS dialog associated with its result even if the caller cancels.
                pendingPermission?.await()
                val result = CompletableDeferred<Unit>()
                pendingPermission = result
                try { permissionLauncher.launch(permissions.required(capability).toTypedArray()) }
                catch (error: Exception) { pendingPermission = null; result.completeExceptionally(error); throw error }
                result.await()
            }
            permissions.state(capability, activity)
        }
    }
    fun notificationAccess(): NotificationAccess {
        val current = com.hea.cli.mobile.task.AndroidTaskNotifications.permissionState(activity)
        val rationale = android.os.Build.VERSION.SDK_INT >= 33 && !current.permissionGranted &&
            activity.shouldShowRequestPermissionRationale(android.Manifest.permission.POST_NOTIFICATIONS)
        return NotificationAccess.resolve(android.os.Build.VERSION.SDK_INT >= 33, current.permissionGranted,
            current.enabled, rationale, notificationPreferences.getBoolean("permissionResult", false))
    }

    /** Query at the moment of the tap, including changes made outside the app. */
    suspend fun manageNotifications() = notificationMutex.withLock {
        withContext(Dispatchers.Main.immediate) {
            if (notificationAccess() == NotificationAccess.NOT_REQUESTED) request(AndroidCapability.NOTIFICATIONS)
            else openNotificationSettings()
            Unit
        }
    }

    /** Explicit foreground actions only. Declining never blocks the transfer. */
    suspend fun offerTransferNotifications() = notificationMutex.withLock {
        withContext(Dispatchers.Main.immediate) {
            if (!activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@withContext
            val prefs = notificationPreferences
            if (notificationAccess() == NotificationAccess.ALLOWED || prefs.getBoolean("shown", false)) return@withContext
            val answer = CompletableDeferred<Boolean>()
            notificationPrompt = answer
            try {
                notificationOffer.value = true
                prefs.edit().putBoolean("shown", true).apply()
                val enable = answer.await()
                notificationOffer.value = false
                if (enable) {
                    if (notificationAccess() == NotificationAccess.NOT_REQUESTED) request(AndroidCapability.NOTIFICATIONS)
                    else {
                        val returned = CompletableDeferred<Unit>()
                        pendingNotificationSettings = returned
                        try { notificationSettingsLauncher.launch(notificationSettingsIntent()); returned.await() }
                        finally { if(pendingNotificationSettings === returned) pendingNotificationSettings = null }
                    }
                }
            } finally {
                if (notificationPrompt === answer) notificationPrompt = null
                notificationOffer.value = false
            }
        }
    }
    fun openNotificationSettings() { activity.startActivity(notificationSettingsIntent()) }
    private fun notificationSettingsIntent(): android.content.Intent {
        val channel = activity.getSystemService(android.app.NotificationManager::class.java)
            .getNotificationChannel(com.hea.cli.mobile.task.AndroidTaskNotifications.CHANNEL)
        val appEnabled = androidx.core.app.NotificationManagerCompat.from(activity).areNotificationsEnabled()
        val intent = android.content.Intent(if (appEnabled && channel?.importance == android.app.NotificationManager.IMPORTANCE_NONE)
            android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS else android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, activity.packageName)
            .putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, com.hea.cli.mobile.task.AndroidTaskNotifications.CHANNEL)
        return intent
    }
    /** System photo picker; grants access to the chosen image/video without broad library permission. */
    suspend fun pickMedia(): Uri? = mutex.withLock { withContext(Dispatchers.Main.immediate) {
        pendingPicker?.await()
        val result = CompletableDeferred<Uri?>(); pendingPicker = result
        try { pickerLauncher.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
        catch (error: Exception) { pendingPicker = null; throw error }
        result.await()
    } }
    suspend fun openDocument(mimeTypes: Array<String>): Uri? = mutex.withLock { withContext(Dispatchers.Main.immediate) {
        pendingDocument?.await()
        val result = CompletableDeferred<Uri?>(); pendingDocument = result
        try { documentLauncher.launch(mimeTypes) } catch (error: Exception) { pendingDocument = null; throw error }; result.await()
    } }
    suspend fun openDirectory(initial: Uri? = null): Uri? = mutex.withLock { withContext(Dispatchers.Main.immediate) {
        pendingTree?.await()
        val result = CompletableDeferred<Uri?>(); pendingTree = result
        try { treeLauncher.launch(initial) } catch (error: Exception) { pendingTree = null; throw error }; result.await()
    } }
    suspend fun chooseDownloadDirectory(): Uri? {
        val directory = openDirectory() ?: return null
        activity.contentResolver.takePersistableUriPermission(directory,
            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        return directory
    }
    suspend fun createDocument(name: String, mimeType: String): Uri? = mutex.withLock { withContext(Dispatchers.Main.immediate) {
        require(name.isNotBlank() && '/' !in name && '\\' !in name)
        pendingOutput?.await()
        val result = CompletableDeferred<Uri?>(); pendingOutput = result
        try { outputLauncher.launch(android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(android.content.Intent.CATEGORY_OPENABLE)
            // The destination is persisted by AndroidDownloadDestinations so a
            // WorkManager retry can continue after process death. Without the
            // persistable/write grants the provider URI is only valid for this
            // activity result and background resume fails on real devices.
            .addFlags(android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            .setType(mimeType).putExtra(android.content.Intent.EXTRA_TITLE, name)) }
        catch (error: Exception) { pendingOutput = null; throw error }
        result.await()
    } }
    /** Camera permission is requested separately only when the user starts capture. */
    suspend fun captureImage(destination: Uri): Boolean = mutex.withLock { withContext(Dispatchers.Main.immediate) {
        require(destination.scheme == "content")
        pendingCapture?.await()
        val result = CompletableDeferred<Boolean>(); pendingCapture = result
        try { captureLauncher.launch(destination) } catch (error: Exception) { pendingCapture = null; throw error }
        result.await()
    } }
    suspend fun share(intent: android.content.Intent) = withContext(Dispatchers.Main.immediate) {
        if (intent.action == android.content.Intent.ACTION_VIEW) {
            try { activity.startActivity(intent) }
            catch (_: android.content.ActivityNotFoundException) {
                throw com.hea.cli.mobile.client.ClientException("external_app_missing")
            }
        } else activity.startActivity(android.content.Intent.createChooser(intent, null))
    }
    fun openAppSettings() { activity.startActivity(AndroidPermissions(activity).settingsIntent()) }

    suspend fun saveDiagnosticBundle(bundle: DiagnosticBundle): Boolean {
        val destination = createDocument("diagnostics.zip", "application/zip") ?: return false
        withContext(Dispatchers.IO) {
            requireNotNull(activity.contentResolver.openInputStream(Uri.parse(bundle.contentId))).use { input ->
                requireNotNull(activity.contentResolver.openOutputStream(destination)).use { output -> input.copyTo(output) }
            }
        }
        return true
    }

}
