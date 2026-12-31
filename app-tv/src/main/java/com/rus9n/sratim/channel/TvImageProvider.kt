package com.rus9n.sratim.channel

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import com.rus9n.sratim.BuildConfig
import com.rus9n.sratim.core.data.ConfigManager
import com.rus9n.sratim.core.network.AuthSessionHelper
import com.rus9n.sratim.core.network.NetworkClient
import com.rus9n.sratim.core.network.ReauthResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Proxies Sratim artwork (posters and backdrops) via a `content://` URI
 * so that Google TV Launcher (`com.google.android.apps.tv.launcherx`) can load images
 * reliably for the **currently active** server using the shared HTTP/2 connection pool
 * and size fallback pipeline. Inactive servers are never contacted.
 */
class TvImageProvider : ContentProvider() {
    companion object {
        val AUTHORITY: String = "${BuildConfig.APPLICATION_ID}.tv.images"
        private const val TAG = "TvImageProvider"

        fun buildImageUri(serverId: String, relativePath: String): Uri {
            val cleanPath = relativePath.trimStart('/')
            val builder = Uri.parse("content://$AUTHORITY/$cleanPath").buildUpon()
            if (serverId.isNotBlank()) {
                builder.appendQueryParameter("srv", serverId)
            }
            return builder.build()
        }
    }

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val context = context ?: return null
        val appContext = context.applicationContext
        val relativePath = uri.path?.trimStart('/') ?: return null
        if (relativePath.isEmpty()) return null

        val requestedServerId = uri.getQueryParameter("srv").orEmpty()

        val activeConfig = try {
            runBlocking {
                ConfigManager(appContext).configFlow.first()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read active config", e)
            return null
        }

        if (!activeConfig.isValid) return null

        // Strict active-server isolation: never serve or fetch artwork for an inactive server URI
        if (requestedServerId.isNotBlank() && activeConfig.id.isNotBlank() && requestedServerId != activeConfig.id) {
            return null
        }

        val cacheDir = File(appContext.cacheDir, "tv_channel_art").apply { mkdirs() }
        val cacheKey = sha256("${activeConfig.id}|${activeConfig.serverUrl.trim()}|$relativePath")
        val cachedFile = File(cacheDir, "$cacheKey.jpg")

        if (!cachedFile.exists() || cachedFile.length() == 0L) {
            try {
                NetworkClient.updateActiveAuth(appContext, activeConfig)
                val baseUrl = NetworkClient.getBaseUrl(appContext, activeConfig.serverUrl)
                val fullUrl = "$baseUrl$relativePath"

                val client = NetworkClient.getImageOkHttpClient(appContext)
                var response = client.newCall(Request.Builder().url(fullUrl).build()).execute()
                if (response.code == 401) {
                    response.close()
                    val reauth = runBlocking {
                        AuthSessionHelper.reauthenticate(appContext, ConfigManager(appContext), activeConfig)
                    }
                    if (reauth is ReauthResult.Success) {
                        NetworkClient.updateActiveAuth(appContext, reauth.updatedConfig)
                        response = client.newCall(Request.Builder().url(fullUrl).build()).execute()
                    } else {
                        Log.w(TAG, "Unauthorized fetching $fullUrl and re-auth did not succeed")
                        return null
                    }
                }

                response.use { res ->
                    if (!res.isSuccessful) {
                        Log.w(TAG, "Failed to download $fullUrl: HTTP ${res.code}")
                        return null
                    }
                    val body = res.body
                    val tempFile = File(cacheDir, "$cacheKey.tmp")
                    FileOutputStream(tempFile).use { out ->
                        body.byteStream().copyTo(out)
                    }
                    if (tempFile.length() > 0L) {
                        tempFile.renameTo(cachedFile)
                    } else {
                        tempFile.delete()
                        return null
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error fetching TV channel image for $relativePath", e)
                return null
            }
        }

        return if (cachedFile.exists() && cachedFile.length() > 0L) {
            ParcelFileDescriptor.open(cachedFile, ParcelFileDescriptor.MODE_READ_ONLY)
        } else {
            null
        }
    }

    override fun getType(uri: Uri): String = "image/jpeg"

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0

    private fun sha256(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }
}
