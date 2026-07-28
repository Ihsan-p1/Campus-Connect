package io.github.ihsanp1.campusconnect.data.remote

import android.content.Context
import android.net.Uri
import android.util.Log
import com.cloudinary.android.MediaManager
import com.cloudinary.android.callback.ErrorInfo
import com.cloudinary.android.callback.UploadCallback
import io.github.ihsanp1.campusconnect.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

private const val TAG = "CloudinaryUploader"

/**
 * Uploads images to Cloudinary using an **unsigned** upload preset.
 *
 * Unsigned uploads need only the cloud name and the preset name, both of which are
 * public identifiers. The signed flow would require the API secret, and anything the
 * app needs at runtime ends up in the APK where it can be extracted — so the secret
 * deliberately never reaches this module.
 */
object CloudinaryUploader {

    /** Folder names used by callers, kept here so the two upload sites cannot drift. */
    const val FOLDER_POSTS = "posts_images"
    const val FOLDER_AVATARS = "profile_pictures"

    val isConfigured: Boolean
        get() = BuildConfig.CLOUDINARY_CLOUD_NAME.isNotEmpty() &&
            BuildConfig.CLOUDINARY_UPLOAD_PRESET.isNotEmpty()

    @Volatile
    private var initialised = false

    /**
     * Uploads [imageUri] and returns its HTTPS URL, or `null` if the upload failed.
     *
     * Safe to call from any dispatcher: the file copy and the network call are both
     * moved to [Dispatchers.IO]. Cancelling the calling coroutine cancels the upload.
     */
    suspend fun upload(context: Context, imageUri: Uri, folder: String): String? {
        if (!ensureInitialised(context)) return null

        val tempFile = withContext(Dispatchers.IO) { copyToCache(context, imageUri) } ?: return null
        return try {
            dispatchUpload(tempFile, folder)
        } finally {
            withContext(Dispatchers.IO) { tempFile.delete() }
        }
    }

    /**
     * [MediaManager.init] throws if called twice, so guard it with a flag rather than
     * catching the exception — the previous code used `MediaManager.get()` inside a
     * try/catch as an initialisation probe, which also swallowed real failures.
     */
    @Synchronized
    private fun ensureInitialised(context: Context): Boolean {
        if (initialised) return true
        if (!isConfigured) {
            Log.e(
                TAG,
                "Cloudinary is not configured. Set CLOUDINARY_CLOUD_NAME and " +
                    "CLOUDINARY_UPLOAD_PRESET in local.properties (see local.properties.example)."
            )
            return false
        }

        return try {
            MediaManager.init(
                context.applicationContext,
                hashMapOf("cloud_name" to BuildConfig.CLOUDINARY_CLOUD_NAME)
            )
            initialised = true
            true
        } catch (e: Exception) {
            Log.e(TAG, "Cloudinary initialisation failed", e)
            false
        }
    }

    /** The SDK only accepts a file path, so content:// URIs have to be staged in the cache. */
    private fun copyToCache(context: Context, imageUri: Uri): File? = try {
        val input = context.contentResolver.openInputStream(imageUri)
        if (input == null) {
            Log.e(TAG, "Could not open the selected image")
            null
        } else {
            File.createTempFile("upload_", ".jpg", context.cacheDir).also { target ->
                input.use { source ->
                    target.outputStream().use { destination -> source.copyTo(destination) }
                }
            }
        }
    } catch (e: Exception) {
        Log.e(TAG, "Could not stage the selected image for upload", e)
        null
    }

    private suspend fun dispatchUpload(file: File, folder: String): String? =
        suspendCancellableCoroutine { continuation ->
            // Each branch checks isActive because the SDK may report a reschedule and
            // then still deliver a terminal callback; resuming twice would crash.
            val callback = object : UploadCallback {
                override fun onStart(requestId: String) = Unit

                override fun onProgress(requestId: String, bytes: Long, totalBytes: Long) = Unit

                override fun onSuccess(requestId: String, resultData: Map<*, *>) {
                    val url = resultData["secure_url"] as? String
                    if (url == null) Log.e(TAG, "Upload succeeded but returned no secure_url")
                    if (continuation.isActive) continuation.resume(url)
                }

                override fun onError(requestId: String, error: ErrorInfo) {
                    Log.e(TAG, "Upload failed: ${error.description}")
                    if (continuation.isActive) continuation.resume(null)
                }

                override fun onReschedule(requestId: String, error: ErrorInfo) {
                    // The SDK will retry in its own time, which outlives this screen.
                    Log.w(TAG, "Upload rescheduled: ${error.description}")
                    if (continuation.isActive) continuation.resume(null)
                }
            }

            val requestId = MediaManager.get()
                .upload(file.absolutePath)
                .unsigned(BuildConfig.CLOUDINARY_UPLOAD_PRESET)
                .option("folder", folder)
                .option("resource_type", "image")
                .callback(callback)
                .dispatch()

            continuation.invokeOnCancellation {
                runCatching { MediaManager.get().cancelRequest(requestId) }
            }
        }
}
