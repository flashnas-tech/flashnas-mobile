package com.hea.cli.mobile.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

internal data class LocalApkIdentity(val name: String, val code: Long, val signers: Set<String>)

internal fun LocalApkIdentity.permitsReplacement(candidate: LocalApkIdentity): Boolean =
    name == candidate.name && candidate.code >= code && signers.isNotEmpty() && signers == candidate.signers

@Suppress("DEPRECATION")
private fun PackageInfo.localIdentity(): LocalApkIdentity {
    val certificates = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
    val fingerprints = certificates.orEmpty().map {
        android.util.Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(it.toByteArray()), android.util.Base64.NO_WRAP)
    }.toSet()
    return LocalApkIdentity(packageName, if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong(), fingerprints)
}

// Inspect and share the same private copy. The document provider cannot swap it after inspection.
@Suppress("DEPRECATION")
internal suspend fun installLocalTestApk(context: Context, uri: Uri) {
    require(uri.scheme == "content")
    var staged: File? = null
    try {
        val installer = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            check(Build.VERSION.SDK_INT < 26 || pm.canRequestPackageInstalls())
            val dir = File(context.cacheDir, "mobile-client/app-update/local")
            check(dir.mkdirs() || dir.isDirectory)
            dir.listFiles()?.filter { it.isFile && it.extension == "apk" }?.forEach { it.delete() }
            val apk = File.createTempFile("test-", ".apk", dir)
            staged = apk
            requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                apk.outputStream().use { output ->
                    val bytes = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(bytes)
                        if (count < 0) break
                        total += count
                        require(total <= 512L * 1024 * 1024)
                        output.write(bytes, 0, count)
                    }
                }
            }
            val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
            val candidate = requireNotNull(pm.getPackageArchiveInfo(apk.path, flags))
            val installed = pm.getPackageInfo(context.packageName, flags)
            require(installed.localIdentity().permitsReplacement(candidate.localIdentity()))
            val fileUri = FileProvider.getUriForFile(context, context.packageName + ".hea.files", apk)
            Intent(Intent.ACTION_VIEW).setDataAndType(fileUri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        currentCoroutineContext().ensureActive()
        context.startActivity(installer)
        staged = null // The system may read asynchronously. Reclaim on the next local selection.
    } finally {
        staged?.delete()
    }
}
