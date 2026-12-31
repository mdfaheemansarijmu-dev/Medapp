package com.example.utils

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object DownloadManagerHelper {
    private const val TAG = "DownloadManagerHelper"
    private const val PREFS_NAME = "download_manager_prefs"
    private const val KEY_LAST_DOWNLOAD_ID = "last_download_id"
    private const val KEY_LAST_FILE_NAME = "last_download_file_name"

    /**
     * Enqueues an APK download using Android's system DownloadManager.
     * Uses the app's external files directory to avoid Android 10+ Scoped Storage access restrictions.
     */
    fun downloadApk(
        context: Context,
        apkUrl: String,
        version: String = ""
    ): Long {
        try {
            val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            require(approvedRelease(apkUrl))
            val cleanVersion = apkUrl.substringAfter("/download/v").substringBefore("/")
            val fileName = "MedPulse-v$cleanVersion.apk"
            val dir = requireNotNull(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS))
            File(dir, fileName).delete()

            val request = DownloadManager.Request(Uri.parse(apkUrl)).apply {
                setTitle("MedPulse Update")
                val desc = if (cleanVersion.isNotEmpty()) "Downloading MedPulse v$cleanVersion..." else "Downloading MedPulse update..."
                setDescription(desc)
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)

                setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, fileName)
                setMimeType("application/vnd.android.package-archive")
                setAllowedOverMetered(true)
                setAllowedOverRoaming(true)
            }

            val downloadId = downloadManager.enqueue(request)

            // Store the download details in SharedPreferences
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putLong(KEY_LAST_DOWNLOAD_ID, downloadId)
                .putString(KEY_LAST_FILE_NAME, fileName)
                .apply()

            Toast.makeText(context, "Download started...", Toast.LENGTH_SHORT).show()
            return downloadId
        } catch (e: Exception) {
            android.util.Log.e("MedPulse", "DownloadManagerHelper operation failed")
            Toast.makeText(context, "Failed to start download: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
            return -1L
        }
    }

    /**
     * Checks if Unknown App Sources permission is granted on Android 8.0+.
     * If not, prompts the user and opens the system settings screen.
     */
    fun checkAndRequestInstallPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (!context.packageManager.canRequestPackageInstalls()) {
                android.util.Log.w("MedPulse", "DownloadManagerHelper operation failed")
                Toast.makeText(
                    context,
                    "Please allow MedPulse to install apps, then tap Install",
                    Toast.LENGTH_LONG
                ).show()
                try {
                    val manageIntent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}")
                    ).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    context.startActivity(manageIntent)
                } catch (e: Exception) {
                    android.util.Log.e("MedPulse", "DownloadManagerHelper operation failed")
                }
                return false
            }
        }
        return true
    }

    /**
     * Installs an APK file using FileProvider and ACTION_VIEW Intent.
     */
    private fun installApk(context: Context, file: File): Boolean {
        if (!file.exists() || file.length() == 0L) {
            android.util.Log.e("MedPulse", "DownloadManagerHelper operation failed")
            Toast.makeText(context, "Update file not found or corrupted", Toast.LENGTH_SHORT).show()
            return false
        }

        try {
            if (!checkAndRequestInstallPermission(context)) {
                return false
            }

            val authority = "${context.packageName}.provider"
            val apkUri = FileProvider.getUriForFile(context, authority, file)

            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
            }

            context.startActivity(installIntent)
            return true
        } catch (e: Exception) {
            android.util.Log.e("MedPulse", "DownloadManagerHelper operation failed")
            Toast.makeText(context, "Error starting installation: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
            return false
        }
    }


    internal fun approvedRelease(url: String): Boolean =
        Regex("https://github[.]com/mdfaheemansarijmu-dev/Medapp/releases/download/v[0-9]+([.][0-9]+){1,3}/MedPulse[.]apk").matches(url)

    @Suppress("DEPRECATION")
    private fun verified(context: Context, file: File): Boolean {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
            else android.content.pm.PackageManager.GET_SIGNATURES
        val current = pm.getPackageInfo(context.packageName, flags)
        val next = pm.getPackageArchiveInfo(file.path, flags) ?: return false
        if (next.packageName != context.packageName) return false
        if (Build.VERSION.SDK_INT >= 28) {
            val signers = current.signingInfo?.apkContentsSigners?.toSet().orEmpty()
            return next.longVersionCode > current.longVersionCode && signers.isNotEmpty() &&
                signers == next.signingInfo?.apkContentsSigners?.toSet()
        }
        val signers = current.signatures?.toSet().orEmpty()
        return next.versionCode > current.versionCode && signers.isNotEmpty() && signers == next.signatures?.toSet()
    }

    suspend fun installApkFromDownloadId(context: Context, downloadId: Long): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (downloadId <= 0 || prefs.getLong(KEY_LAST_DOWNLOAD_ID, -1L) != downloadId) return false
        val file = withContext(Dispatchers.IO) {
            val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val candidate = File(dir, "$downloadId.apk")
            try {
                check(manager.getUriForDownloadedFile(downloadId) != null)
                android.os.ParcelFileDescriptor.AutoCloseInputStream(manager.openDownloadedFile(downloadId)).use { input ->
                    candidate.outputStream().use { output -> input.copyTo(output) }
                }
                check(verified(context, candidate))
                candidate
            } catch (_: Exception) {
                candidate.delete()
                null
            }
        }
        if (file == null) {
            Toast.makeText(context, "Unable to verify this update. Download the official release again.", Toast.LENGTH_LONG).show()
            return false
        }
        return installApk(context, file)
    }

    suspend fun installLatestDownloadedApk(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return installApkFromDownloadId(context, prefs.getLong(KEY_LAST_DOWNLOAD_ID, -1L))
    }
}
