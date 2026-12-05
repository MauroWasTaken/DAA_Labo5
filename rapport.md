# DAA – Laboratoire n°5

- Mermoud Yann
- Gorgerat Julien
- Costa dos Santos Mauro

## Implémentation

L'application comporte une seule `Activity` affichant une `RecyclerView` en grille (`GridLayoutManager`, 3 colonnes) des images `0.jpg` à `10000.jpg` servies par `https://daa.iict.ch/images/`. Le code est réparti en quatre classes :

- **`MainActivity`** : met en place la `RecyclerView` et le menu, crée l'`ImageRepository` et l'adapter en lui transmettant `lifecycleScope`, enregistre la tâche périodique de nettoyage et lance la tâche ponctuelle depuis le bouton du menu.
- **`GalleryAdapter`** : chaque `ImageViewHolder` affiche une `ProgressBar`, puis lance une Coroutine qui lit l'image depuis le cache ou, à défaut, la télécharge et l'écrit dans le cache, la décode et l'affiche. Le `Job` est conservé pour être annulé lors du recyclage de la vue.
- **`ImageRepository`** : regroupe les étapes sous forme de fonctions suspensives, chacune exécutée sur le `Dispatcher` adapté :

  | Étape                                    | Fonction        | `Dispatcher`        |
  | :--------------------------------------- | :-------------- | :------------------ |
  | Lecture du cache (validité de 5 minutes) | `readFromCache` | `IO`                |
  | Téléchargement HTTP                      | `downloadImage` | `IO` (paramétrable) |
  | Écriture dans le cache                   | `writeToCache`  | `IO`                |
  | Décodage du JPEG                         | `decodeImage`   | `Default`           |
  | Mise à jour de l'`ImageView`             | `displayImage`  | `Main`              |

- **`CleanCacheWorker`** : `CoroutineWorker` qui supprime les fichiers du répertoire de cache des images. Il est utilisé à la fois par la tâche ponctuelle et par la tâche périodique (toutes les 15 minutes).

Les images sont stockées dans un sous-répertoire dédié (`cacheDir/images`) afin que le nettoyage ne touche pas aux autres fichiers de cache de l'application. L'écriture passe par un fichier temporaire renommé ensuite, de sorte qu'une lecture ne tombe jamais sur une image à moitié écrite. Par mesure de robustesse, la taille d'une image téléchargée est limitée (5 Mo) et le décodage est sous-échantillonné pour les images de grande taille, afin qu'une réponse anormale du serveur ne puisse pas provoquer d'`OutOfMemoryError`.

## Partie 3

### Question 3.1

Lorsqu'un utilisateur fait défiler la `RecyclerView`, les `ViewHolder` sortant de l'écran sont placés dans le pool de recyclage afin d'être réutilisés pour de nouveaux éléments. Si une Coroutine de téléchargement restait active sur un `ViewHolder` recyclé :

1. Elle gaspillerait de la bande passante et du CPU pour une image qui n'est plus visible.
2. Pire, une fois terminée, elle pourrait écraser la nouvelle image entre-temps associée à ce `ViewHolder` (effet de _flickering_ / mauvaise image affichée).

Notre solution garantit l'arrêt de la Coroutine à **trois niveaux complémentaires** dans [GalleryAdapter.kt](DAA_Labo5/app/src/main/java/ch/heigvd/iict/daa/template/GalleryAdapter.kt) :

1. **Stockage d'une référence au `Job` dans chaque `ImageViewHolder`** (`private var loadJob: Job? = null`).
2. **Annulation dans `onViewRecycled` (et `onFailedToRecycleView`)** dès que la `RecyclerView` place la vue dans le pool de recyclage. Nous annulons également en préambule de `bind(imageId)` par sécurité : ce n'est pas indispensable avec le cycle normal de la `RecyclerView` (un `ViewHolder` réutilisé depuis le cache de premier niveau `mCachedViews` l'est pour la même position, sans nouvel appel à `onBindViewHolder`), mais cela garantit qu'un `ViewHolder` n'a jamais deux chargements actifs en même temps, quel que soit le chemin d'appel :

```kotlin
override fun onViewRecycled(holder: ImageViewHolder) {
    super.onViewRecycled(holder)
    holder.cancelJob()
    activeHolders.remove(holder)
}

inner class ImageViewHolder(
    private val binding: ItemImageBinding,
) : RecyclerView.ViewHolder(binding.root) {

    private var loadJob: Job? = null

    fun bind(imageId: Int) {
        cancelJob() // Sécurité supplémentaire avant de lancer un nouveau chargement
        binding.imageView.setImageBitmap(null)
        binding.imageView.visibility = View.INVISIBLE
        binding.progressBar.visibility = View.VISIBLE

        loadJob = coroutineScope.launch {
            val bytes = imageRepository.readFromCache(imageId)
                ?: imageRepository.downloadImage(imageId)?.also { downloaded ->
                    imageRepository.writeToCache(imageId, downloaded)
                }
            val bitmap = bytes?.let { imageRepository.decodeImage(it) }
            displayImage(bitmap, imageId)
        }
    }

    fun cancelJob() {
        loadJob?.cancel()
        loadJob = null
    }
}
```

3. **Annulation coopérative dans les fonctions suspensives** : En Kotlin, l'annulation d'une Coroutine est _coopérative_. Aux points de suspension (`withContext`) ainsi que dans la boucle de lecture réseau par blocs (`input.read(buffer)` suivi de `ensureActive()`) et avant la mise à jour de l'UI dans `displayImage`, `ensureActive()` lève immédiatement `CancellationException` si le `Job` a été annulé, interrompant le téléchargement en cours et empêchant toute modification tardive de l'`ImageView`.

---

### Question 3.2

#### Solution mise en œuvre

Dans [MainActivity.kt](DAA_Labo5/app/src/main/java/ch/heigvd/iict/daa/template/MainActivity.kt), nous passons `lifecycleScope` (fourni par `androidx.lifecycle:lifecycle-runtime-ktx`) au constructeur de `GalleryAdapter` :

```kotlin
val imageRepository = ImageRepository(cacheDir)
galleryAdapter = GalleryAdapter(lifecycleScope, imageRepository)
```

`lifecycleScope` est lié au cycle de vie (`Lifecycle`) de l'`Activity` et repose en interne sur `SupervisorJob() + Dispatchers.Main.immediate` :

- Grâce à la **concurrence structurée (_structured concurrency_)**, chaque `coroutineScope.launch { ... }` exécuté dans un `ViewHolder` crée un `Job` enfant rattaché au `SupervisorJob` de `lifecycleScope`.
- L'utilisation interne d'un `SupervisorJob` permet d'annuler individuellement le `Job` d'une vue recyclée sans affecter le scope parent ni les autres vues.
- Lorsque l'utilisateur quitte l'`Activity` et que celle-ci atteint l'état `Lifecycle.State.DESTROYED` (`onDestroy()`), `lifecycleScope` s'annule automatiquement, propageant l'annulation à **toutes** les Coroutines enfants encore actives. (Notre `onDetachedFromRecyclerView` annule également les `ViewHolder` actifs, mais ce callback n'est appelé que lorsque l'adapter est détaché de la `RecyclerView`, par exemple via `setAdapter(null)`, et non à la destruction de l'`Activity` : c'est bien `lifecycleScope` qui garantit l'arrêt dans ce cas.)

#### Est-ce la solution la plus adaptée ?

- **Par rapport à un `CoroutineScope` géré manuellement** (`CoroutineScope(SupervisorJob() + Dispatchers.Main)` avec `scope.cancel()` dans `onDestroy()`) : **oui**, `lifecycleScope` est nettement préférable car il élimine le code répétitif et tout risque d'oubli d'appel à `cancel()` provoquant des fuites mémoire (_memory leaks_).
- **Limite lors des changements de configuration (ex. rotation d'écran)** : `lifecycleScope` est lié à l'instance de l'`Activity`. Lors d'une rotation d'écran, Android détruit puis recrée l'`Activity` (`onDestroy()` puis `onCreate()`), ce qui annule les téléchargements en cours alors que l'utilisateur n'a pas réellement quitté l'écran.
  - Dans une architecture MVVM complète, on combinerait volontiers **deux niveaux de scopes** :
    1. **`viewModelScope` (dans un `ViewModel`)** pour orchestrer les téléchargements et la mise en cache mémoire/disque afin qu'ils survivent aux rotations d'écran et ne soient stoppés que dans `ViewModel.onCleared()` lorsque l'utilisateur quitte _définitivement_ l'`Activity`.
    2. **`lifecycleScope` / scope de vue** dans l'`Adapter`/`Activity` uniquement pour collecter/afficher le résultat dans les `ImageView` (car un `ViewModel` ne doit jamais référencer de `View` ou `ViewHolder`).
  - Enfin, si l'on souhaitait également suspendre/stopper les téléchargements dès que l'application passe en arrière-plan (`onStop()`, sans être détruite), l'utilisation de `lifecycleScope.launch` seul continue tant que `onDestroy()` n'est pas appelé ; on utiliserait alors `repeatOnLifecycle(Lifecycle.State.STARTED)` ou une annulation dans `onStop()`. Pour une simple activité de galerie, `lifecycleScope` offre le meilleur compromis simplicité / robustesse.

---

### Question 3.3

#### Analyse théorique des Dispatchers standards

- **`Dispatchers.Main`** : Exécute le code sur l'_UI thread_. Inutilisable pour du réseau (provoque `NetworkOnMainThreadException` et fige le rendu à 60/120 Hz).
- **`Dispatchers.Default`** : Dimensionné pour les calculs intensifs CPU, avec un nombre de threads égal au nombre de cœurs logiques du processeur (`max(2, nb_coeurs)`, typiquement 4 à 8 sur smartphone). L'utiliser pour des appels réseau bloquants (`HttpURLConnection`) bloquerait tous les threads en attente d'entrées/sorties socket (consommant 0 % de CPU mais monopolisant le pool), **affamant le décodage JPEG** (`BitmapFactory.decodeByteArray`) qui a réellement besoin du CPU.
- **`Dispatchers.IO`** : Conçu spécifiquement pour les opérations d'entrées/sorties bloquantes (réseau, fichiers). Il dispose d'un pool élastique pouvant monter jusqu'à **`max(64, nb_coeurs)` threads**. Lorsqu'un thread bloque en attente de la réponse HTTP du serveur, d'autres threads peuvent poursuivre d'autres téléchargements ou lectures disque en parallèle.

#### Nuance importante : `Dispatchers.IO` pur (64 threads) vs `Dispatchers.IO.limitedParallelism(k)`

Bien que `Dispatchers.IO` soit le plus adapté parmi les trois `Dispatchers` standards, autoriser jusqu'à **64 téléchargements HTTP simultanés vers le même serveur** présente trois inconvénients en conditions réelles (notamment sur réseau mobile 3G/4G) :

1. **Surcharge des handshakes TCP/TLS** : Si des dizaines de requêtes démarrent exactement au même instant sur un pool froid, `HttpsURLConnection` ouvre autant de connexions TLS simultanées au lieu de réutiliser un petit nombre de connexions persistantes (_HTTP Keep-Alive_).
2. **Partage de bande passante sur lien lent (3G)** : Télécharger 40 images simultanément divise la bande passante par 40 ; toutes les `ProgressBar` tournent longtemps avant de s'afficher presque en même temps, au lieu d'afficher progressivement les premières images rapidement.
3. **Contention avec le cache disque** : Si 64 requêtes réseau lentes saturent `Dispatchers.IO` (lors d'un scroll rapide), les lectures locales rapides `readFromCache()` sur `Dispatchers.IO` peuvent être retardées derrière les threads réseau bloqués.

Une amélioration possible serait d'utiliser **`Dispatchers.IO.limitedParallelism(k)`** (par exemple `k = 6` à `8`, à l'instar des navigateurs web qui limitent à 6 connexions par hôte) pour le téléchargement réseau, tout en conservant `Dispatchers.IO` pour les accès fichiers locaux (`readFromCache` / `writeToCache`) et `Dispatchers.Default` pour le décodage `Bitmap`. `limitedParallelism` crée une vue bornée qui réutilise les threads de `Dispatchers.IO`. Nous ne l'avons pas mise en œuvre dans l'application : `ImageRepository` accepte le `Dispatcher` de téléchargement en paramètre, mais utilise `Dispatchers.IO` par défaut.

#### Illustration expérimentale (Tests effectués)

Un benchmark JUnit ([DispatcherBenchmarkTest.kt](DAA_Labo5/app/src/test/java/ch/heigvd/iict/daa/template/DispatcherBenchmarkTest.kt)) a été exécuté sur **48 images** téléchargées réellement depuis `https://daa.iict.ch/images/` (machine à 8 cœurs logiques) :

| Dispatcher utilisé pour `downloadImage`               | Temps total (48 images) | Observation                                                                                                          |
| :---------------------------------------------------- | :---------------------: | :------------------------------------------------------------------------------------------------------------------- |
| `Dispatchers.IO.limitedParallelism(1)` _(séquentiel)_ |      **1 414 ms**       | Très lent : chaque requête attend la fin de la précédente.                                                           |
| `Dispatchers.IO.limitedParallelism(4)`                |       **316 ms**        | Gain ×4,5 : le parallélisme masque la latence réseau.                                                                |
| `Dispatchers.IO.limitedParallelism(8)`                |       **107 ms**        | Du même ordre que les deux lignes suivantes.                                                                         |
| `Dispatchers.Default` _(8 cœurs CPU)_                 |        **95 ms**        | Du même ordre ; ici aucun décodage ne tourne en parallèle, donc la concurrence avec `decodeImage` n'est pas visible. |
| `Dispatchers.IO` _(jusqu'à 64 threads)_               |       **168 ms**        | Du même ordre de grandeur.                                                                                           |

**Limites de cette mesure :** il s'agit d'une exécution unique, sur une JVM de bureau et non sur un appareil Android ou un réseau mobile. De plus, les `Dispatchers` sont testés l'un après l'autre dans la même JVM : le pool de connexions Keep-Alive de `HttpURLConnection` étant global, les mesures suivantes profitent des connexions ouvertes par les précédentes. Les écarts entre 95, 107 et 168 ms ne sont donc pas significatifs. La seule conclusion robuste est que le parallélisme apporte un gain important par rapport au téléchargement séquentiel.

**Conclusion :** Le choix de **`Dispatchers.IO`** est justifié par la nature des opérations (entrées/sorties bloquantes) plutôt que par ce benchmark : `Main` est interdit pour le réseau, et `Default` dispose de trop peu de threads, qui seraient bloqués sur les sockets au détriment du décodage. Une vue bornée `limitedParallelism(k)` reste une piste d'amélioration à valider par des mesures sur appareil réel.

---

### Question 3.4

Contrairement à l'ancien `ListView`, `RecyclerView` ne fournit volontairement pas de `OnItemClickListener` natif afin de laisser une flexibilité totale sur les interactions des sous-vues.

#### 1. Mise en place de la détection du clic

La bonne pratique consiste à passer une **fonction de rappel (lambda)** `private val onImageClick: (Int) -> Unit` au constructeur de `GalleryAdapter`, et d'enregistrer le `View.OnClickListener` **une seule fois lors de la création du `ViewHolder`** (dans son bloc `init`) plutôt qu'à chaque `onBindViewHolder` (évitant ainsi d'allouer un objet listener à chaque défilement) :

```kotlin
class GalleryAdapter(
    private val coroutineScope: CoroutineScope,
    private val imageRepository: ImageRepository,
    private val onImageClick: (imageId: Int) -> Unit,
) : RecyclerView.Adapter<GalleryAdapter.ImageViewHolder>() {

    inner class ImageViewHolder(
        private val binding: ItemImageBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        init {
            binding.root.setOnClickListener {
                val position = bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) {
                    onImageClick(position)
                }
            }
        }
        // ...
    }
}
```

> La vérification `bindingAdapterPosition != RecyclerView.NO_POSITION` est essentielle : elle protège contre un clic survenant pendant une animation de suppression/rafraîchissement où la vue n'est momentanément plus associée à une position valide. Dans `MainActivity`, la lambda lance ensuite une seconde `Activity` (ou un `DialogFragment` / `Fragment`) en lui passant l'`imageId` via un `Intent` extra.

#### 2. Mise en place du feedback visuel sur la bonne vue

Pour que l'utilisateur voie clairement l'onde tactile Material (_Ripple effect_) sur l'item cliqué :

1. Rendre le conteneur racine de l'item ([item_image.xml](DAA_Labo5/app/src/main/res/layout/item_image.xml)) cliquable et focusable : `android:clickable="true"` et `android:focusable="true"`.
2. Appliquer l'attribut système **`android:foreground="?attr/selectableItemBackground"`** sur le conteneur racine (ou sur l'`ImageView`) **plutôt que `android:background`** ! En effet, comme l'`ImageView` opaque (`scaleType="centerCrop"`) recouvre toute la surface de la cellule, un ripple placé en `android:background` du parent serait masqué _derrière_ l'image. Placé en **`android:foreground`**, l'effet d'onde s'affiche par-dessus l'image exactement à l'endroit du doigt de l'utilisateur et reste borné aux limites de cette seule cellule :

```xml
<androidx.constraintlayout.widget.ConstraintLayout
    xmlns:android="http://schemas.android.com/apk/res/android"
    android:layout_width="match_parent"
    android:layout_height="wrap_content"
    android:clickable="true"
    android:focusable="true"
    android:foreground="?attr/selectableItemBackground">
    <!-- ImageView + ProgressBar -->
</androidx.constraintlayout.widget.ConstraintLayout>
```

---

## Partie 4 — Nettoyage automatique avec WorkManager

### Question 4.1

L'exécution d'une tâche `WorkManager` via `enqueue(...)` / `enqueueUniqueWork(...)` est **asynchrone** : si l'on appelait `galleryAdapter.notifyDataSetChanged()` immédiatement après `enqueueUniqueWork`, la `RecyclerView` relancerait aussitôt `readFromCache()` **avant même que le `CleanCacheWorker` n'ait terminé de supprimer les fichiers**, réaffichant ainsi les anciennes images du cache !

Pour garantir que la galerie ne se rafraîchisse qu'**une fois le cache effectivement vidé**, nous observons l'état (`WorkInfo`) de la requête ponctuelle par son identifiant (`oneTimeRequest.id`) via le `Flow` exposé par `WorkManager` (`getWorkInfoByIdFlow` — ou de manière équivalente `getWorkInfoByIdLiveData`) dans [MainActivity.kt](DAA_Labo5/app/src/main/java/ch/heigvd/iict/daa/template/MainActivity.kt) :

```kotlin
private fun triggerManualCacheCleanup() {
    manualCleanupObserverJob?.cancel()
    galleryAdapter.cancelAllJobs() // Stoppe les téléchargements/écritures en cours

    // Le Worker calcule lui-même le répertoire à vider (aucun chemin passé en paramètre)
    val oneTimeRequest = OneTimeWorkRequestBuilder<CleanCacheWorker>().build()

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
            galleryAdapter.refreshAll() // Appelle cancelAllJobs() + notifyDataSetChanged()
        }
    }
}
```

Ainsi :

1. Les Coroutines d'images en cours sont d'abord annulées (`cancelAllJobs()`) pour limiter les écritures tardives dans le cache pendant le nettoyage. L'annulation étant coopérative, une écriture disque déjà commencée (`writeBytes`) se termine tout de même : dans le pire des cas, un fichier peut être recréé juste après le nettoyage. C'est sans conséquence ici, puisqu'il contient une image valide qui sera de toute façon supprimée au prochain nettoyage.
2. `enqueueUniqueWork(..., ExistingWorkPolicy.REPLACE, ...)` évite l'empilement de nettoyages si l'utilisateur appuie plusieurs fois rapidement sur le bouton du menu.
3. Dès que le `CleanCacheWorker` passe à l'état `WorkInfo.State.SUCCEEDED`, `galleryAdapter.refreshAll()` est appelé sur le thread principal (`lifecycleScope`), réaffichant les `ProgressBar` et forçant le re-téléchargement des images visibles.

---

### Question 4.2

#### 1. Éviter l'enregistrement multiple de la tâche périodique

Si l'on utilisait simplement `WorkManager.enqueue(periodicWorkRequest)` dans `onCreate()`, une nouvelle tâche périodique serait ajoutée à chaque lancement de l'application ou rotation de l'écran. Pour éviter tout doublon, il faut utiliser **`enqueueUniquePeriodicWork`** en associant un **nom unique** (`"periodic_cache_cleanup"`) et la politique **`ExistingPeriodicWorkPolicy.KEEP`** :

```kotlin
val periodicWorkRequest = PeriodicWorkRequestBuilder<CleanCacheWorker>(
    15L,
    TimeUnit.MINUTES,
)
    .setInitialDelay(15L, TimeUnit.MINUTES)
    .build()

WorkManager.getInstance(applicationContext).enqueueUniquePeriodicWork(
    "periodic_cache_cleanup",
    ExistingPeriodicWorkPolicy.KEEP,
    periodicWorkRequest,
)
```

Avec `ExistingPeriodicWorkPolicy.KEEP`, si une tâche périodique portant le nom `"periodic_cache_cleanup"` est déjà enregistrée et active, `WorkManager` la conserve telle quelle (y compris son timer courant) et ignore la nouvelle requête.

#### 2. Comment `WorkManager` enregistre les tâches périodiques en interne

Lorsqu'une tâche est soumise à `WorkManager` :

1. **Persistance locale (Room / SQLite)** : `WorkManager` enregistre immédiatement toutes les métadonnées de la tâche dans une **base de données SQLite interne gérée avec Room** (`androidx.work.workdb`, située dans `no_backup/androidx.work.workdb`) : identifiant UUID, nom unique (`WorkName`), classe du `Worker`, paramètres sérialisés (`inputData`), contraintes éventuelles, état courant (`ENQUEUED`, `RUNNING`, ...), intervalle de répétition (minimum de 15 minutes imposé par `WorkManager` pour une tâche périodique) et horodatage de la dernière exécution.
2. **Délégation à l'ordonnanceur système** :
   - Sur **API 23+ (Android 6.0+)** — ce qui couvre notre `minSdk = 23` — `WorkManager` délègue la planification en arrière-plan au **`JobScheduler`** natif d'Android (`SystemJobScheduler` / `SystemJobService`), en respectant les mécanismes d'économie d'énergie du système (_Doze mode_, _App Standby Buckets_). _(Sur les anciennes API < 23, il utilisait une combinaison d'`AlarmManager` et de `BroadcastReceiver`)._
   - Parallèlement, si le processus de l'application est déjà actif, un `GreedyScheduler` interne peut exécuter directement les tâches prêtes sans délai inutile.
   - Une fois qu'une exécution d'une tâche périodique se termine (`Result.success()`), `WorkManager` réinitialise son état à `ENQUEUED` dans `workdb` et calcule la prochaine fenêtre d'exécution (+15 minutes) auprès du `JobScheduler`.

#### 3. Ré-enregistrement automatique après le redémarrage du téléphone

`WorkManager` survit automatiquement au redémarrage de l'appareil grâce à **deux mécanismes complémentaires** intégrés à son `AndroidManifest.xml` fusionné automatiquement dans l'application :

1. **Réception du redémarrage via `RescheduleReceiver`** :
   - Le manifeste interne de `work-runtime` déclare un `BroadcastReceiver` nommé `androidx.work.impl.background.systemalarm.RescheduleReceiver` abonné à l'intent système **`android.intent.action.BOOT_COMPLETED`** (ainsi qu'aux changements d'heure/fuseau horaire `TIME_SET` / `TIMEZONE_CHANGED`), accompagné de la permission **`android.permission.RECEIVE_BOOT_COMPLETED`**.
2. **Restauration depuis `androidx.work.workdb`** :
   - Lorsque le téléphone redémarre et que l'utilisateur déverrouille l'appareil, le système Android diffuse `ACTION_BOOT_COMPLETED` (ou relance `SystemJobService`).
   - `WorkManager` s'initialise automatiquement (via `androidx.startup.InitializationProvider`), interroge sa base SQLite persistante **`androidx.work.workdb`**, récupère toutes les tâches non terminées (dont les tâches périodiques enregistrées) et, via `ForceStopRunnable`, les **re-planifie auprès du `JobScheduler`**. Les jobs `JobScheduler` étant perdus au redémarrage, c'est cette re-planification depuis la base `workdb` qui garantit la survie des tâches.
