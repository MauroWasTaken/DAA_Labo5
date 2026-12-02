package ch.heigvd.iict.daa.template

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView
import ch.heigvd.iict.daa.template.databinding.ItemImageBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Adapteur affichant la galerie d'images (0.jpg à 10000.jpg) dans la [RecyclerView].
 * Chaque [ImageViewHolder] gère sa propre Coroutine (liée au [coroutineScope] de l'Activité)
 * et l'annule dès que la vue est recyclée ou réattribuée.
 *
 * @author Mermoud Yann
 * @author Gorgerat Julien
 * @author Costa dos Santos Mauro
 */
class GalleryAdapter(
    private val coroutineScope: CoroutineScope,
    private val imageRepository: ImageRepository,
    private val numImages: Int = DEFAULT_IMAGE_COUNT,
) : RecyclerView.Adapter<GalleryAdapter.ImageViewHolder>() {

    private val activeHolders = mutableSetOf<ImageViewHolder>()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ImageViewHolder {
        val binding = ItemImageBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return ImageViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ImageViewHolder, position: Int) {
        activeHolders.add(holder)
        holder.bind(position)
    }

    override fun onViewRecycled(holder: ImageViewHolder) {
        super.onViewRecycled(holder)
        holder.cancelJob()
        activeHolders.remove(holder)
    }

    override fun onFailedToRecycleView(holder: ImageViewHolder): Boolean {
        holder.cancelJob()
        activeHolders.remove(holder)
        return super.onFailedToRecycleView(holder)
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        super.onDetachedFromRecyclerView(recyclerView)
        cancelAllJobs()
        activeHolders.clear()
    }

    override fun getItemCount(): Int = numImages

    fun cancelAllJobs() {
        activeHolders.forEach { it.cancelJob() }
    }

    @SuppressLint("NotifyDataSetChanged")
    fun refreshAll() {
        cancelAllJobs()
        notifyDataSetChanged()
    }

    inner class ImageViewHolder(
        private val binding: ItemImageBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        private var loadJob: Job? = null

        fun bind(imageId: Int) {
            cancelJob()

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

        private suspend fun displayImage(bitmap: Bitmap?, imageId: Int) = withContext(Dispatchers.Main) {
            ensureActive()
            binding.progressBar.visibility = View.GONE
            if (bitmap != null) {
                binding.imageView.scaleType = ImageView.ScaleType.CENTER_CROP
                binding.imageView.setImageBitmap(bitmap)
                binding.imageView.contentDescription = binding.root.context.getString(
                    R.string.image_content_description,
                    imageId,
                )
                binding.imageView.visibility = View.VISIBLE
            } else {
                binding.imageView.scaleType = ImageView.ScaleType.CENTER_INSIDE
                binding.imageView.setImageResource(android.R.drawable.ic_menu_report_image)
                binding.imageView.contentDescription = null
                binding.imageView.visibility = View.VISIBLE
            }
        }
    }

    companion object {
        const val DEFAULT_IMAGE_COUNT = 10_001
    }
}