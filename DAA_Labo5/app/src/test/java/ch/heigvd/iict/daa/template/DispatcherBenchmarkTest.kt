package ch.heigvd.iict.daa.template

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.system.measureTimeMillis

/**
 * Tests unitaires du cache et benchmark comparatif des Dispatchers
 * pour illustrer la question 3.3 du rapport.
 *
 * @author Mermoud Yann
 * @author Gorgerat Julien
 * @author Costa dos Santos Mauro
 */
class DispatcherBenchmarkTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun cacheReadWriteAndExpirationWorks() = runBlocking {
        val cacheDir = tempFolder.newFolder("cache_test")
        val repository = ImageRepository(cacheDir)
        val sampleBytes = byteArrayOf(1, 2, 3, 4, 5)

        assertNull(repository.readFromCache(42))

        repository.writeToCache(42, sampleBytes)
        val cached = repository.readFromCache(42)
        assertNotNull(cached)
        assertEquals(sampleBytes.toList(), cached!!.toList())

        val cachedFile = cacheDir.resolve("42.jpg")
        cachedFile.setLastModified(System.currentTimeMillis() - ImageRepository.CACHE_VALIDITY_MS - 1_000L)
        assertNull(repository.readFromCache(42))
    }

    // Dépend du réseau et du serveur distant : à lancer manuellement, pas dans la suite de tests standard
    @Ignore("Benchmark réseau manuel (question 3.3)")
    @Test
    fun benchmarkDownloadDispatchers() = runBlocking {
        val imageCount = 48
        val cpuCores = Runtime.getRuntime().availableProcessors()

        val dispatchersToTest = linkedMapOf(
            "Dispatchers.IO.limitedParallelism(1) [Séquentiel]" to Dispatchers.IO.limitedParallelism(1),
            "Dispatchers.IO.limitedParallelism(4)" to Dispatchers.IO.limitedParallelism(4),
            "Dispatchers.IO.limitedParallelism(8)" to Dispatchers.IO.limitedParallelism(8),
            "Dispatchers.Default ($cpuCores coeurs CPU)" to Dispatchers.Default,
            "Dispatchers.IO (jusqu'à 64 threads)" to Dispatchers.IO,
        )

        val warmupRepo = ImageRepository(tempFolder.newFolder("warmup"), Dispatchers.IO)
        warmupRepo.downloadImage(0)

        println("=== Benchmark Téléchargement de $imageCount images (https://daa.iict.ch/images/) ===")
        println("Nombre de coeurs logiques JVM : $cpuCores")
        for ((name, dispatcher) in dispatchersToTest) {
            val repo = ImageRepository(tempFolder.newFolder(), dispatcher)
            var successCount = 0
            val elapsedMs = measureTimeMillis {
                val results = (0 until imageCount).map { id ->
                    async { repo.downloadImage(id) }
                }.awaitAll()
                successCount = results.count { it?.isNotEmpty() == true }
            }
            println(String.format("%-52s -> %5d ms (%d/%d images)", name, elapsedMs, successCount, imageCount))
            assertEquals(imageCount, successCount)
        }
    }
}
