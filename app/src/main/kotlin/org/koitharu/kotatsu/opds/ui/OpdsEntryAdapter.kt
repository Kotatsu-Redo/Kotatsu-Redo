package org.koitharu.kotatsu.opds.ui

import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil3.ImageLoader
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.request.error
import coil3.request.placeholder
import coil3.request.target
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.databinding.ItemOpdsEntryBinding
import org.koitharu.kotatsu.opds.data.OpdsCatalogue
import org.koitharu.kotatsu.opds.data.OpdsEntry
import org.koitharu.kotatsu.opds.data.OpdsFormat

class OpdsEntryAdapter(
	private val coil: ImageLoader,
	private val catalogue: OpdsCatalogue?,
	private val onClick: (OpdsEntry) -> Unit,
) : ListAdapter<OpdsEntry, OpdsEntryAdapter.Holder>(Diff) {

	override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
		val binding = ItemOpdsEntryBinding.inflate(LayoutInflater.from(parent.context), parent, false)
		return Holder(binding).also { holder ->
			binding.root.setOnClickListener {
				val position = holder.bindingAdapterPosition
				if (position != RecyclerView.NO_POSITION) onClick(getItem(position))
			}
		}
	}

	override fun onBindViewHolder(holder: Holder, position: Int) {
		val entry = getItem(position)
		val b = holder.binding
		b.textViewTitle.text = entry.title
		if (entry.isBook) {
			b.textViewAuthor.text = entry.authors.joinToString(", ")
			b.textViewAuthor.visibility = if (entry.authors.isEmpty()) View.GONE else View.VISIBLE
			b.textViewFormats.text = entry.sortedAcquisitions.map { it.format }.distinct()
				.filter { it.isSupported || it == OpdsFormat.PDF }
				.joinToString(", ") { it.name }
			b.textViewFormats.visibility = if (b.textViewFormats.text.isEmpty()) View.GONE else View.VISIBLE
			b.imageViewCover.loadCover(coil, catalogue, entry.thumbnailUrl ?: entry.coverUrl, R.drawable.ic_book_page)
		} else {
			b.textViewAuthor.text = entry.summary.orEmpty()
			b.textViewAuthor.visibility = if (entry.summary.isNullOrEmpty()) View.GONE else View.VISIBLE
			b.textViewFormats.visibility = View.GONE
			b.imageViewCover.loadCover(coil, catalogue, entry.thumbnailUrl, R.drawable.ic_folder_file)
		}
	}

	class Holder(val binding: ItemOpdsEntryBinding) : RecyclerView.ViewHolder(binding.root)

	private object Diff : DiffUtil.ItemCallback<OpdsEntry>() {

		override fun areItemsTheSame(oldItem: OpdsEntry, newItem: OpdsEntry) = oldItem === newItem

		override fun areContentsTheSame(oldItem: OpdsEntry, newItem: OpdsEntry) = oldItem === newItem
	}
}

/**
 * Loads a cover from the catalogue. The data is an android Uri on purpose: the app's image proxy only rewrites String
 * and HttpUrl data, and catalogue addresses must never be handed to a third-party proxy. The login is sent only to the
 * catalogue's own host.
 */
fun ImageView.loadCover(coil: ImageLoader, catalogue: OpdsCatalogue?, url: String?, placeholder: Int) {
	if (url == null) {
		// An icon, not a cover: shown whole in the middle, where cropping it to the cover's shape stretched it
		scaleType = ImageView.ScaleType.CENTER_INSIDE
		setImageResource(placeholder)
		return
	}
	scaleType = ImageView.ScaleType.CENTER_CROP
	val auth = catalogue?.authHeaderFor(url)
	val request = ImageRequest.Builder(context)
		.data(Uri.parse(url))
		.placeholder(placeholder)
		.error(placeholder)
		.crossfade(true)
		.apply {
			if (auth != null) {
				httpHeaders(NetworkHeaders.Builder().set("Authorization", auth).build())
			}
		}
		.target(this)
		.build()
	coil.enqueue(request)
}
