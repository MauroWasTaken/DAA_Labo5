package ch.heigvd.iict.daa.template

import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import ch.heigvd.iict.daa.template.databinding.ActivityMainBinding
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * Activité principale affichant la galerie d'images sous forme de grille
 * et gérant le nettoyage ponctuel et périodique du cache via [WorkManager].
 *
 * @author Mermoud Yann
 * @author Gorgerat Julien
 * @author Costa dos Santos Mauro
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var galleryAdapter: GalleryAdapter
    private var manualCleanupObserverJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Depuis Android 15 (SDK 35), le mode edge-to-edge doit être activé
        enableEdgeToEdge()

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Gestion des marges système (barres d'état et de navigation)
        ViewCompat.setOnApplyWindowInsetsListener(binding.main) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, 0)
            binding.recyclerView.setPadding(0, 0, 0, systemBars.bottom)
            insets
        }

        val imageRepository = ImageRepository(cacheDir)
        galleryAdapter = GalleryAdapter(lifecycleScope, imageRepository)

        binding.recyclerView.apply {
            layoutManager = GridLayoutManager(this@MainActivity, GRID_SPAN_COUNT)
            setHasFixedSize(true)
            adapter = galleryAdapter
        }

        schedulePeriodicCacheCleanup()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_clear_cache -> {
                triggerManualCacheCleanup()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    /**
     * Enregistre un [CleanCacheWorker] périodique s'exécutant toutes les 15 minutes
     * sans dupliquer la tâche si elle est déjà planifiée ([ExistingPeriodicWorkPolicy.KEEP]).
     */
    private fun schedulePeriodicCacheCleanup() {
        val inputData = workDataOf(CleanCacheWorker.KEY_CACHE_DIR to cacheDir.absolutePath)
        val periodicWorkRequest = PeriodicWorkRequestBuilder<CleanCacheWorker>(
            PERIODIC_CLEANUP_MINUTES,
            TimeUnit.MINUTES,
        )
            .setInitialDelay(PERIODIC_CLEANUP_MINUTES, TimeUnit.MINUTES)
            .setInputData(inputData)
            .build()

        WorkManager.getInstance(applicationContext).enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            periodicWorkRequest,
        )
    }

    /**
     * Lance manuellement le [CleanCacheWorker] via un [OneTimeWorkRequestBuilder],
     * puis rafraîchit la [androidx.recyclerview.widget.RecyclerView] dès que le nettoyage est terminé.
     */
    private fun triggerManualCacheCleanup() {
        manualCleanupObserverJob?.cancel()
        galleryAdapter.cancelAllJobs()

        val inputData = workDataOf(CleanCacheWorker.KEY_CACHE_DIR to cacheDir.absolutePath)
        val oneTimeRequest = OneTimeWorkRequestBuilder<CleanCacheWorker>()
            .setInputData(inputData)
            .build()

        val workManager = WorkManager.getInstance(applicationContext)
        workManager.enqueueUniqueWork(
            UNIQUE_MANUAL_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            oneTimeRequest,
        )

        manualCleanupObserverJob = lifecycleScope.launch {
            val finalInfo = workManager.getWorkInfoByIdFlow(oneTimeRequest.id)
                .filterNotNull()
                .first { it.state.isFinished }

            if (finalInfo.state == WorkInfo.State.SUCCEEDED) {
                galleryAdapter.refreshAll()
            }
        }
    }

    companion object {
        private const val GRID_SPAN_COUNT = 3
        private const val PERIODIC_CLEANUP_MINUTES = 15L
        private const val UNIQUE_PERIODIC_WORK_NAME = "periodic_cache_cleanup"
        private const val UNIQUE_MANUAL_WORK_NAME = "manual_cache_cleanup"
    }
}
