package com.huji.couchmirage.utils

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.StorageException
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

object ModelDownloadHelper {

    private const val TAG = "ModelDownloadHelper"
    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 60_000
    private const val DOWNLOAD_POOL_SIZE = 3

    // Bounded pool: large concurrent downloads (e.g. ARCompareActivity placing
    // 5 models at once combined with retries) must not spawn unbounded threads.
    private val ioExecutor = Executors.newFixedThreadPool(
        DOWNLOAD_POOL_SIZE,
        object : ThreadFactory {
            private val counter = AtomicInteger(1)
            override fun newThread(r: Runnable) = Thread(r, "model-download-${counter.getAndIncrement()}").apply {
                isDaemon = true
            }
        }
    )
    private val mainHandler = Handler(Looper.getMainLooper())

    fun downloadToFile(
        modelUrl: String,
        targetFile: File,
        onSuccess: () -> Unit,
        onFailure: (Exception) -> Unit
    ) {
        val normalized = modelUrl.trim()
        if (normalized.isEmpty()) {
            postFailure(IllegalArgumentException("Model URL is empty"), onFailure)
            return
        }

        targetFile.parentFile?.mkdirs()
        Log.d(TAG, "Download start url=${safeUrl(normalized)} -> ${targetFile.absolutePath}")

        if (normalized.startsWith("http://", ignoreCase = true) ||
            normalized.startsWith("https://", ignoreCase = true)
        ) {
            if (isFirebaseStorageUrl(normalized)) {
                downloadFromFirebaseUrlPreferred(
                    url = normalized,
                    targetFile = targetFile,
                    onSuccess = onSuccess,
                    onFailure = onFailure
                )
            } else {
                downloadFromHttp(
                    url = normalized,
                    targetFile = targetFile,
                    onSuccess = {
                        Log.d(TAG, "HTTP download success: ${targetFile.absolutePath}")
                        postSuccess(onSuccess)
                    },
                    onFailure = { httpError ->
                        postFailure(normalizeError(httpError), onFailure)
                    }
                )
            }
            return
        }

        downloadFromStoragePathOrGs(normalized, targetFile, onSuccess, onFailure)
    }

    fun toUserMessage(error: Throwable): String {
        val storageError = findStorageError(error)
        if (storageError != null) {
            return when (storageError.errorCode) {
                StorageException.ERROR_OBJECT_NOT_FOUND -> "Model fayli topilmadi (Storage object yo'q)."
                StorageException.ERROR_NOT_AUTHENTICATED ->
                    "Model yuklab bo'lmadi: autentifikatsiya talab qilinmoqda."
                StorageException.ERROR_NOT_AUTHORIZED ->
                    "Model yuklab bo'lmadi: Storage ruxsatlari cheklangan."
                StorageException.ERROR_RETRY_LIMIT_EXCEEDED ->
                    "Model yuklab bo'lmadi: tarmoq vaqti tugadi."
                else -> storageError.message ?: "Model yuklab bo'lmadi."
            }
        }
        return error.message?.takeIf { it.isNotBlank() } ?: "Model yuklab bo'lmadi."
    }

    private fun downloadFromStoragePathOrGs(
        modelUrl: String,
        targetFile: File,
        onSuccess: () -> Unit,
        onFailure: (Exception) -> Unit
    ) {
        val storage = FirebaseStorage.getInstance()
        val reference = try {
            when {
                modelUrl.startsWith("gs://", ignoreCase = true) -> storage.getReferenceFromUrl(modelUrl)
                else -> storage.reference.child(modelUrl.trimStart('/'))
            }
        } catch (e: Exception) {
            postFailure(normalizeError(e), onFailure)
            return
        }

        reference.getFile(targetFile)
            .addOnSuccessListener {
                Log.d(TAG, "Firebase SDK download success: ${targetFile.absolutePath}")
                onSuccess()
            }
            .addOnFailureListener { e ->
                runCatching { targetFile.delete() }
                Log.e(TAG, "Firebase SDK download failed: ${e.message}", e)
                postFailure(normalizeError(e), onFailure)
            }
    }

    private fun downloadFromFirebaseUrl(
        url: String,
        targetFile: File,
        onSuccess: () -> Unit,
        onFailure: (Exception) -> Unit,
        fallbackError: Exception
    ) {
        val storage = FirebaseStorage.getInstance()
        val reference = try {
            storage.getReferenceFromUrl(url)
        } catch (e: Exception) {
            postFailure(normalizeError(fallbackError), onFailure)
            return
        }

        reference.getFile(targetFile)
            .addOnSuccessListener {
                Log.d(TAG, "Firebase SDK fallback success: ${targetFile.absolutePath}")
                onSuccess()
            }
            .addOnFailureListener { storageError ->
                runCatching { targetFile.delete() }
                val combined = Exception(
                    "Model yuklab bo'lmadi. HTTP va Firebase Storage usullari muvaffaqiyatsiz.",
                    storageError
                ).apply {
                    addSuppressed(fallbackError)
                }
                Log.e(TAG, "Firebase SDK fallback failed: ${storageError.message}", storageError)
                postFailure(normalizeError(combined), onFailure)
            }
    }

    private fun downloadFromFirebaseUrlPreferred(
        url: String,
        targetFile: File,
        onSuccess: () -> Unit,
        onFailure: (Exception) -> Unit
    ) {
        val storage = FirebaseStorage.getInstance()
        val reference = try {
            storage.getReferenceFromUrl(url)
        } catch (e: Exception) {
            Log.w(TAG, "Firebase URL parse failed, using HTTP: ${e.message}")
            downloadFromHttp(
                url = url,
                targetFile = targetFile,
                onSuccess = {
                    Log.d(TAG, "HTTP download success: ${targetFile.absolutePath}")
                    postSuccess(onSuccess)
                },
                onFailure = { httpError ->
                    postFailure(normalizeError(httpError), onFailure)
                }
            )
            return
        }

        reference.getFile(targetFile)
            .addOnSuccessListener {
                Log.d(TAG, "Firebase SDK preferred download success: ${targetFile.absolutePath}")
                onSuccess()
            }
            .addOnFailureListener { storageError ->
                runCatching { targetFile.delete() }
                Log.w(
                    TAG,
                    "Firebase SDK preferred download failed, trying HTTP fallback: ${storageError.message}",
                    storageError
                )
                downloadFromHttp(
                    url = url,
                    targetFile = targetFile,
                    onSuccess = {
                        Log.d(TAG, "HTTP fallback success after SDK failure: ${targetFile.absolutePath}")
                        postSuccess(onSuccess)
                    },
                    onFailure = { httpError ->
                        val combined = Exception(
                            "Model yuklab bo'lmadi. Firebase SDK va HTTP ikkalasi ham muvaffaqiyatsiz.",
                            httpError
                        ).apply {
                            addSuppressed(storageError)
                        }
                        postFailure(normalizeError(combined), onFailure)
                    }
                )
            }
    }

    private fun downloadFromHttp(
        url: String,
        targetFile: File,
        onSuccess: () -> Unit,
        onFailure: (Exception) -> Unit
    ) {
        ioExecutor.execute {
            var connection: HttpURLConnection? = null
            val partial = File(targetFile.absolutePath + ".part")
            try {
                runCatching { partial.delete() }

                connection = (URL(url).openConnection() as? HttpURLConnection)
                    ?: throw IOException("Unsupported URL connection")
                connection.instanceFollowRedirects = true
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = READ_TIMEOUT_MS
                connection.requestMethod = "GET"
                connection.connect()

                val code = connection.responseCode
                if (code !in 200..299) {
                    throw IOException("HTTP $code while downloading model")
                }

                connection.inputStream.use { input ->
                    partial.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }

                if (!partial.exists() || partial.length() == 0L) {
                    throw IOException("Downloaded file is empty")
                }

                if (targetFile.exists()) {
                    runCatching { targetFile.delete() }
                }
                if (!partial.renameTo(targetFile)) {
                    partial.copyTo(targetFile, overwrite = true)
                    runCatching { partial.delete() }
                }

                Log.d(TAG, "HTTP download completed: ${targetFile.absolutePath}")
                onSuccess()
            } catch (e: Exception) {
                runCatching { partial.delete() }
                runCatching { targetFile.delete() }
                Log.e(TAG, "HTTP model download failed for $url", e)
                onFailure(normalizeError(e))
            } finally {
                connection?.disconnect()
            }
        }
    }

    private fun isFirebaseStorageUrl(url: String): Boolean {
        val normalized = url.lowercase()
        return normalized.startsWith("https://firebasestorage.googleapis.com/") ||
            normalized.startsWith("http://firebasestorage.googleapis.com/") ||
            normalized.startsWith("https://storage.googleapis.com/") ||
            normalized.startsWith("http://storage.googleapis.com/")
    }

    private fun normalizeError(error: Throwable): Exception {
        return if (error is Exception) error else Exception(error.message ?: "Model download error", error)
    }

    private fun safeUrl(url: String): String {
        return if (url.length > 160) "${url.take(160)}..." else url
    }

    private fun postSuccess(onSuccess: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            onSuccess()
        } else {
            mainHandler.post(onSuccess)
        }
    }

    private fun postFailure(error: Exception, onFailure: (Exception) -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            onFailure(error)
        } else {
            mainHandler.post { onFailure(error) }
        }
    }

    private fun findStorageError(error: Throwable): StorageException? {
        if (error is StorageException) return error
        error.suppressed.forEach { suppressed ->
            if (suppressed is StorageException) return suppressed
        }
        val cause = error.cause
        if (cause is StorageException) return cause
        return null
    }
}
