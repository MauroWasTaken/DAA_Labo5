package ch.heigvd.iict.daa.template

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * Gestionnaire responsable de la lecture/écriture du cache disque,
 * du téléchargement réseau et du décodage des images sur les Dispatchers appropriés.
 *
 * @author Mermoud Yann
 * @author Gorgerat Julien
 * @author Costa dos Santos Mauro
 */
class ImageRepository(
    private val cacheDir: File,
    private val downloadDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    suspend fun readFromCache(imageId: Int): ByteArray? = withContext(Dispatchers.IO) {
        ensureActive()
        val cachedFile = File(cacheDir, "$imageId.jpg")
        if (!cachedFile.exists()) {
            return@withContext null
        }

        val fileAgeMs = System.currentTimeMillis() - cachedFile.lastModified()
        if (fileAgeMs !in 0..<CACHE_VALIDITY_MS) {
            return@withContext null
        }

        try {
            val bytes = cachedFile.readBytes()
            ensureActive()
            bytes.takeIf { it.isNotEmpty() }
        } catch (e: IOException) {
            ensureActive()
            Log.w(TAG, "Erreur lors de la lecture du cache pour l'image $imageId", e)
            null
        }
    }

    @Suppress("BlockingMethodInNonBlockingContext")
    suspend fun downloadImage(imageId: Int): ByteArray? = withContext(downloadDispatcher) {
        ensureActive()
        val url = URL("$BASE_URL/$imageId.jpg")
        var connection: HttpURLConnection? = null
        try {
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                useCaches = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
            }

            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "Code HTTP inattendu (${connection.responseCode}) pour l'image $imageId")
                return@withContext null
            }

            // Refuse les réponses trop volumineuses (annoncées ou réelles) pour éviter un OutOfMemoryError
            if (connection.contentLength > MAX_IMAGE_BYTES) {
                Log.w(TAG, "Image $imageId trop volumineuse (${connection.contentLength} octets)")
                return@withContext null
            }

            ensureActive()
            val output = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var bytesRead: Int
                while (input.read(buffer).also { bytesRead = it } != -1) {
                    ensureActive()
                    if (output.size() + bytesRead > MAX_IMAGE_BYTES) {
                        Log.w(TAG, "Image $imageId dépasse la taille maximale autorisée")
                        return@withContext null
                    }
                    output.write(buffer, 0, bytesRead)
                }
            }
            ensureActive()
            output.toByteArray().takeIf { it.isNotEmpty() }
        } catch (e: IOException) {
            ensureActive()
            Log.w(TAG, "Erreur réseau lors du téléchargement de l'image $imageId", e)
            null
        } finally {
            connection?.disconnect()
        }
    }

    suspend fun writeToCache(imageId: Int, bytes: ByteArray) = withContext(Dispatchers.IO) {
        ensureActive()
        var tempFile: File? = null
        try {
            if (!cacheDir.exists()) {
                cacheDir.mkdirs()
            }
            tempFile = File.createTempFile("img_${imageId}_", ".tmp", cacheDir)
            val targetFile = File(cacheDir, "$imageId.jpg")
            tempFile.writeBytes(bytes)
            if (!tempFile.renameTo(targetFile)) {
                targetFile.writeBytes(bytes)
            }
        } catch (e: IOException) {
            ensureActive()
            Log.w(TAG, "Erreur lors de l'écriture dans le cache pour l'image $imageId", e)
        } finally {
            if (tempFile?.exists() == true) {
                tempFile.delete()
            }
        }
    }

    suspend fun decodeImage(bytes: ByteArray): Bitmap? = withContext(Dispatchers.Default) {
        ensureActive()
        // Lecture des dimensions seules, puis sous-échantillonnage pour ne pas décoder
        // en pleine résolution une image affichée en vignette (protège aussi des "decompression bombs")
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) {
            return@withContext null
        }

        var sampleSize = 1
        while (options.outWidth / (sampleSize * 2) >= MAX_DECODE_DIMENSION_PX &&
            options.outHeight / (sampleSize * 2) >= MAX_DECODE_DIMENSION_PX
        ) {
            sampleSize *= 2
        }
        options.inJustDecodeBounds = false
        options.inSampleSize = sampleSize

        ensureActive()
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        ensureActive()
        bitmap
    }

    companion object {
        private const val TAG = "ImageRepository"
        private const val BASE_URL = "https://daa.iict.ch/images"
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 10_000
        private const val MAX_IMAGE_BYTES = 5 * 1024 * 1024
        private const val MAX_DECODE_DIMENSION_PX = 512
        private const val CACHE_SUBDIR = "images"
        val CACHE_VALIDITY_MS: Long = TimeUnit.MINUTES.toMillis(5)

        /** Sous-répertoire du cache réservé aux images, seul répertoire vidé par [CleanCacheWorker]. */
        fun imageCacheDir(context: Context): File = File(context.cacheDir, CACHE_SUBDIR)
    }
}