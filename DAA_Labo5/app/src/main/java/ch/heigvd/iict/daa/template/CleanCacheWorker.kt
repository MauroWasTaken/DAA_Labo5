package ch.heigvd.iict.daa.template

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * [CoroutineWorker] chargé de supprimer tous les fichiers présents dans le répertoire de cache
 * dont le chemin est transmis en paramètre via [inputData].
 *
 * @author Mermoud Yann
 * @author Gorgerat Julien
 * @author Costa dos Santos Mauro
 */
class CleanCacheWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val cachePath = inputData.getString(KEY_CACHE_DIR)
        if (cachePath.isNullOrBlank()) {
            Log.e(TAG, "Chemin du cache manquant dans inputData")
            return@withContext Result.failure()
        }

        val cacheDirectory = File(cachePath)
        if (!cacheDirectory.exists() || !cacheDirectory.isDirectory) {
            return@withContext Result.success()
        }

        var deletedCount = 0
        cacheDirectory.listFiles()?.forEach { file ->
            if (file.isFile && file.delete()) {
                deletedCount++
            }
        }
        Log.d(TAG, "Nettoyage du cache terminé : $deletedCount fichier(s) supprimé(s)")
        Result.success()
    }

    companion object {
        private const val TAG = "CleanCacheWorker"
        const val KEY_CACHE_DIR = "key_cache_dir"
    }
}
