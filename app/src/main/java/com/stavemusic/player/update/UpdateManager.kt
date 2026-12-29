package com.stavemusic.player.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.stavemusic.player.BuildConfig
import com.stavemusic.player.diagnostics.AppDiagnostics
import com.stavemusic.player.network.NetworkClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class AppUpdateInfo(
    val latestVersionCode: Int,
    val latestVersionName: String,
    val currentVersionCode: Int,
    val currentVersionName: String,
    val title: String,
    val releaseNotes: String,
    val apkUrl: String,
    val sha256: String,
    val isMandatory: Boolean
)

object UpdateManager {
    private const val TAG = "UpdateManager"
    private val SHA256_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")
    private val downloadHttpClient = com.stavemusic.player.network.StaveHttpClient.externalClientBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    fun isSelfUpdateEnabled(flag: Boolean = BuildConfig.ENABLE_SELF_UPDATE): Boolean = flag

    internal fun parseManifestJson(
        json: String,
        currentCode: Int = BuildConfig.VERSION_CODE,
        currentName: String = BuildConfig.VERSION_NAME,
    ): AppUpdateInfo? {
        val root = runCatching { com.google.gson.JsonParser.parseString(json).asJsonObject }.getOrNull()
            ?: return null
        val latestCode = root.get("latest_version_code")?.takeIf { !it.isJsonNull }?.asInt
            ?: root.get("versionCode")?.takeIf { !it.isJsonNull }?.asInt
            ?: return null
        if (latestCode <= currentCode) return null

        val latestName = root.get("latest_version_name")?.takeIf { !it.isJsonNull }?.asString
            ?: root.get("versionName")?.takeIf { !it.isJsonNull }?.asString
            ?: latestCode.toString()
        val minRequiredCode = root.get("min_required_version_code")?.takeIf { !it.isJsonNull }?.asInt ?: 0
        val title = root.get("title")?.takeIf { !it.isJsonNull }?.asString
            ?: "Nuova versione disponibile"
        val releaseNotes = root.get("release_notes")?.takeIf { !it.isJsonNull }?.asString
            ?: root.get("releaseNotes")?.takeIf { !it.isJsonNull }?.asString
            ?: "Miglioramenti generali delle prestazioni e stabilità."
        val apkUrl = root.get("apk_url")?.takeIf { !it.isJsonNull }?.asString
            ?: root.get("url")?.takeIf { !it.isJsonNull }?.asString
            ?: ""
        val sha256 = root.get("sha256")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
        val isMandatoryFlag = root.get("is_mandatory")?.takeIf { !it.isJsonNull }?.asBoolean ?: false

        return AppUpdateInfo(
            latestVersionCode = latestCode,
            latestVersionName = latestName,
            currentVersionCode = currentCode,
            currentVersionName = currentName,
            title = title,
            releaseNotes = releaseNotes,
            apkUrl = apkUrl,
            sha256 = sha256,
            isMandatory = isMandatoryFlag || currentCode < minRequiredCode
        )
    }

    suspend fun checkForUpdates(
        manifestUrl: String = BuildConfig.STAVE_UPDATE_MANIFEST_URL,
    ): AppUpdateInfo? = withContext(Dispatchers.IO) {
        if (!isSelfUpdateEnabled()) return@withContext null
        val trimmedUrl = manifestUrl.trim()
        if (trimmedUrl.isBlank() || !trimmedUrl.startsWith("https://", ignoreCase = true)) {
            return@withContext null
        }
        try {
            val request = Request.Builder()
                .url(trimmedUrl)
                .header("User-Agent", "StaveApp/${BuildConfig.VERSION_NAME}")
                .header("Accept", "application/json")
                .build()

            val body = downloadHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    AppDiagnostics.log("update", "Controllo manifest statico fallito: HTTP ${response.code}")
                    return@use null
                }
                if (!response.request.url.isHttps) {
                    AppDiagnostics.log("update", "Redirect non HTTPS bloccato per manifest aggiornamenti")
                    return@use null
                }
                response.body?.string()
            } ?: return@withContext null

            val info = parseManifestJson(body, BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME)
            if (info != null) {
                AppDiagnostics.log(
                    "update",
                    "Aggiornamento disponibile da GitHub Releases: v${info.latestVersionName} (code ${info.latestVersionCode}) > v${info.currentVersionName} (${info.currentVersionCode})"
                )
            }
            info
        } catch (e: Exception) {
            Log.e(TAG, "Errore controllo aggiornamenti: ${e.message}", e)
            AppDiagnostics.log("update", "Errore controllo aggiornamenti: ${e.message}", e)
            null
        }
    }

    fun canInstallPackages(context: Context): Boolean {
        if (!isSelfUpdateEnabled()) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun openInstallPermissionSettings(context: Context) {
        if (!isSelfUpdateEnabled()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (e: Exception) {
                try {
                    val fallbackIntent = Intent(Settings.ACTION_SECURITY_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(fallbackIntent)
                } catch (e2: Exception) {
                    Log.e(TAG, "Impossibile aprire le impostazioni di installazione", e2)
                }
            }
        }
    }

    /**
     * Restituisce esclusivamente la directory privata interna `cacheDir/updates`,
     * allineata a `<cache-path name="updates" path="updates/" />` in `file_paths.xml`,
     * prevenendo finestre TOCTOU su storage esterno condiviso (F-08 + F-23).
     */
    fun getApkStorageDirectory(context: Context): File {
        return File(context.cacheDir, "updates").apply { mkdirs() }
    }

    internal fun isValidSha256(sha256: String): Boolean = SHA256_HEX_REGEX.matches(sha256.trim())

    internal fun resolveHttpsUpdateUrls(rawUrl: String, preferredBase: String?, remoteBase: String?): List<String> {
        val trimmed = rawUrl.trim()
        if (trimmed.isBlank()) return emptyList()
        val result = mutableListOf<String>()
        if (trimmed.startsWith("/")) {
            listOfNotNull(preferredBase, remoteBase)
                .map { it.trim().trimEnd('/') }
                .filter { it.startsWith("https://", ignoreCase = true) }
                .forEach { base ->
                    val candidate = base + trimmed
                    if (candidate !in result) result.add(candidate)
                }
        } else if (trimmed.startsWith("https://", ignoreCase = true)) {
            result.add(trimmed)
        }
        return result
    }

    suspend fun downloadAndInstall(
        context: Context,
        updateInfo: AppUpdateInfo,
        onProgress: (Float) -> Unit,
        onDownloaded: (File) -> Unit = {},
        onError: (String) -> Unit
    ) = withContext(Dispatchers.IO) {
        if (!isSelfUpdateEnabled()) {
            withContext(Dispatchers.Main) {
                onError("Aggiornamenti in-app disabilitati su questa build.")
            }
            return@withContext
        }
        val expectedSha256 = updateInfo.sha256.trim()
        if (!isValidSha256(expectedSha256)) {
            AppDiagnostics.log("update", "Aggiornamento bloccato: checksum SHA-256 mancante o malformato")
            withContext(Dispatchers.Main) {
                onError("Aggiornamento bloccato: verifica di integrità SHA-256 non disponibile.")
            }
            return@withContext
        }

        val targetUrls = resolveHttpsUpdateUrls(
            rawUrl = updateInfo.apkUrl,
            preferredBase = null,
            remoteBase = null
        )
        if (targetUrls.isEmpty()) {
            AppDiagnostics.log("update", "URL aggiornamento rifiutato: HTTPS obbligatorio (${updateInfo.apkUrl})")
            withContext(Dispatchers.Main) {
                onError("URL di aggiornamento non sicuro (HTTPS obbligatorio).")
            }
            return@withContext
        }

        val updatesDir = getApkStorageDirectory(context)
        val apkFile = File(updatesDir, "stave_update_${updateInfo.latestVersionCode}.apk")

        var downloadSuccess = false
        var lastErrorMsg = ""

        for (targetUrl in targetUrls) {
            try {
                if (apkFile.exists()) {
                    apkFile.delete()
                }

                AppDiagnostics.log("update", "Tentativo download APK HTTPS da: $targetUrl")
                val request = Request.Builder()
                    .url(targetUrl)
                    .header("User-Agent", "StaveApp/${BuildConfig.VERSION_NAME}")
                    .build()

                downloadHttpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        lastErrorMsg = "HTTP ${response.code} da $targetUrl"
                        AppDiagnostics.log("update", "Fallito con codice $lastErrorMsg")
                        return@use
                    }

                    val finalUrl = response.request.url
                    if (!finalUrl.isHttps) {
                        lastErrorMsg = "Redirect verso protocollo non sicuro bloccato"
                        AppDiagnostics.log("update", "Bloccato redirect non HTTPS: $finalUrl")
                        return@use
                    }

                    val body = response.body
                    if (body == null) {
                        lastErrorMsg = "Risposta vuota da $targetUrl"
                        return@use
                    }

                    val totalBytes = body.contentLength()
                    var downloadedBytes = 0L

                    body.byteStream().use { input ->
                        FileOutputStream(apkFile).use { output ->
                            val buffer = ByteArray(32 * 1024)
                            var bytesRead: Int
                            while (input.read(buffer).also { bytesRead = it } != -1) {
                                output.write(buffer, 0, bytesRead)
                                downloadedBytes += bytesRead
                                if (totalBytes > 0) {
                                    onProgress(downloadedBytes.toFloat() / totalBytes)
                                }
                            }
                            output.flush()
                        }
                    }

                    // 1. Verifica obbligatoria Checksum SHA-256
                    val computedHash = calculateSha256(apkFile)
                    if (!computedHash.equals(expectedSha256, ignoreCase = true)) {
                        apkFile.delete()
                        AppDiagnostics.log("update", "Verifica SHA-256 fallita per l'APK da $targetUrl (computed=$computedHash, expected=$expectedSha256)")
                        lastErrorMsg = "Integrità dell'APK non valida (SHA-256 mismatch)"
                        return@use
                    }

                    // 2. Verifica obbligatoria corrispondenza certificato di firma con l'app installata
                    if (!verifyApkSignatureMatchesInstalledApp(context, apkFile)) {
                        apkFile.delete()
                        AppDiagnostics.log("update", "Verifica certificato firma APK fallita per $targetUrl")
                        lastErrorMsg = "Firma digitale dell'APK non compatibile con l'applicazione installata"
                        return@use
                    }

                    downloadSuccess = true
                    AppDiagnostics.log("update", "APK verificato (SHA-256 + firma) da $targetUrl: ${apkFile.length()} bytes")
                }

                if (downloadSuccess) {
                    withContext(Dispatchers.Main) {
                        onDownloaded(apkFile)
                        installApk(context, apkFile)
                    }
                    break
                }
            } catch (e: Exception) {
                apkFile.delete()
                lastErrorMsg = e.localizedMessage ?: e.message ?: "Errore di connessione"
                AppDiagnostics.log("update", "Fallito download da $targetUrl: $lastErrorMsg, provo fallback...")
            }
        }

        if (!downloadSuccess) {
            Log.e(TAG, "Tutti i tentativi di download APK sono falliti: $lastErrorMsg")
            AppDiagnostics.log("update", "Tutti i tentativi di download falliti: $lastErrorMsg")
            withContext(Dispatchers.Main) {
                onError("Errore durante il download: $lastErrorMsg")
            }
        }
    }

    fun installApk(context: Context, apkFile: File) {
        if (!isSelfUpdateEnabled()) return
        try {
            if (!canInstallPackages(context)) {
                openInstallPermissionSettings(context)
                return
            }

            if (!apkFile.exists() || apkFile.length() == 0L) {
                AppDiagnostics.log("update", "File APK inesistente o vuoto per l'installazione")
                return
            }

            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )

            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

            // Grant permission to all resolving package installer handlers explicitly
            val resInfoList = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.queryIntentActivities(
                    intent,
                    PackageManager.ResolveInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.queryIntentActivities(intent, 0)
            }

            for (resolveInfo in resInfoList) {
                val packageName = resolveInfo.activityInfo.packageName
                context.grantUriPermission(packageName, contentUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

            context.startActivity(intent)
            AppDiagnostics.log("update", "Lanciato intent di installazione per $contentUri")
        } catch (e: Exception) {
            Log.e(TAG, "Errore apertura installer APK: ${e.message}", e)
            AppDiagnostics.log("update", "Errore apertura installer APK", e)
        }
    }

    fun openBrowserDownload(context: Context, downloadUrl: String) {
        try {
            val resolvedUrl = resolveHttpsUpdateUrls(
                rawUrl = downloadUrl,
                preferredBase = NetworkClient.getPreferredBaseUrl(),
                remoteBase = NetworkClient.REMOTE_URL
            ).firstOrNull()
            if (resolvedUrl == null) {
                AppDiagnostics.log("update", "Bloccato openBrowserDownload su URL non HTTPS: $downloadUrl")
                return
            }
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(resolvedUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            AppDiagnostics.log("update", "Aperto browser per download APK: $resolvedUrl")
        } catch (e: Exception) {
            Log.e(TAG, "Impossibile aprire browser per download: ${e.message}", e)
            AppDiagnostics.log("update", "Impossibile aprire browser", e)
        }
    }

    /**
     * Verifica che l'APK scaricato abbia lo stesso packageName e almeno un certificato
     * di firma SHA-256 identico a quello dell'applicazione attualmente installata.
     */
    private fun verifyApkSignatureMatchesInstalledApp(context: Context, apkFile: File): Boolean {
        return try {
            val pm = context.packageManager
            val installedInfo = getInstalledPackageInfoWithSignatures(pm, context.packageName) ?: return false
            val archiveInfo = getArchivePackageInfoWithSignatures(pm, apkFile.absolutePath) ?: return false

            if (archiveInfo.packageName != context.packageName) {
                AppDiagnostics.log("update", "PackageName APK non corrispondente: ${archiveInfo.packageName}")
                return false
            }

            val installedDigests = extractSigningCertificateDigests(installedInfo)
            val archiveDigests = extractSigningCertificateDigests(archiveInfo)
            installedDigests.isNotEmpty() &&
                archiveDigests.isNotEmpty() &&
                installedDigests == archiveDigests
        } catch (e: Exception) {
            AppDiagnostics.log("update", "Errore verifica firma APK: ${e.message}", e)
            false
        }
    }

    private fun getInstalledPackageInfoWithSignatures(pm: PackageManager, packageName: String): PackageInfo? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(
                packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
        }
    }

    private fun getArchivePackageInfoWithSignatures(pm: PackageManager, archivePath: String): PackageInfo? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(
                archivePath,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(archivePath, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(archivePath, PackageManager.GET_SIGNATURES)
        }
    }

    private fun extractSigningCertificateDigests(info: PackageInfo): Set<String> {
        val signatures: Array<Signature> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return emptySet()
            if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo.signingCertificateHistory
            }
        } else {
            @Suppress("DEPRECATION")
            info.signatures ?: return emptySet()
        }
        val md = MessageDigest.getInstance("SHA-256")
        return signatures.map { sig ->
            md.reset()
            md.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    private fun calculateSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(32 * 1024)
            var bytesRead: Int
            while (stream.read(buffer).also { bytesRead = it } != -1) {
                digest.update(buffer, 0, bytesRead)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
