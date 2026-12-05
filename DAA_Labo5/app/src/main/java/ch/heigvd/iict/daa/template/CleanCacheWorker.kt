package ch.heigvd.iict.daa.template

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * [CoroutineWorker] chargé de supprimer tous les fichiers présents dans le répertoire
 * de cache des images ([ImageRepository.imageCacheDir]). Le répertoire est calculé par le
 * Worker lui-même plutôt que reçu en paramètre, afin qu'il ne puisse vider aucun autre dossier.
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
        val cacheDirectory = ImageRepository.imageCacheDir(applicationContext)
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
    }
}
