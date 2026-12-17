package org.koitharu.kotatsu.opds.ui

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.MarginLayoutParams
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.lifecycle.ViewModel
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.settings.sources.catalog.SourcesCatalogSection
import org.koitharu.kotatsu.core.util.ext.consumeAllSystemBarsInsets
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.databinding.ActivityOpdsCataloguesBinding
import org.koitharu.kotatsu.databinding.DialogOpdsCatalogueBinding
import org.koitharu.kotatsu.databinding.ItemOpdsCatalogueBinding
import org.koitharu.kotatsu.opds.data.OpdsCatalogue
import org.koitharu.kotatsu.opds.data.OpdsCatalogueStore
import org.koitharu.kotatsu.opds.data.isInsecureWithPassword
import javax.inject.Inject

@HiltViewModel
class OpdsCataloguesViewModel @Inject constructor(
	val store: OpdsCatalogueStore,
) : ViewModel()

/** The saved catalogues: tap one to browse it, or add, edit and delete them. */
@AndroidEntryPoint
class OpdsCataloguesActivity : BaseActivity<ActivityOpdsCataloguesBinding>() {

	private val viewModel: OpdsCataloguesViewModel by viewModels()

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityOpdsCataloguesBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		val adapter = Adapter(
			onOpen = { OpdsBrowseActivity.start(this, it.id) },
			onEdit = { showEditDialog(it) },
			onRemove = { confirmRemove(it) },
		)
		viewBinding.recyclerView.adapter = adapter
		viewBinding.fabAdd.setOnClickListener { showEditDialog(null) }
		viewBinding.buttonBrowseOnlineSources.setOnClickListener {
			router.openSourcesCatalog(SourcesCatalogSection.BOOKS_NOVELS)
		}
		viewModel.store.catalogues.observe(this) {
			adapter.submitList(it)
			viewBinding.layoutEmpty.isVisible = it.isEmpty()
		}
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val barsInsets = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		viewBinding.fabAdd.updateLayoutParams<MarginLayoutParams> {
			rightMargin = topMargin + barsInsets.right
			leftMargin = topMargin + barsInsets.left
			bottomMargin = topMargin + barsInsets.bottom
		}
		viewBinding.appbar.updatePadding(left = barsInsets.left, right = barsInsets.right, top = barsInsets.top)
		viewBinding.recyclerView.updatePadding(left = barsInsets.left, right = barsInsets.right)
		return insets.consumeAllSystemBarsInsets()
	}

	private fun confirmRemove(catalogue: OpdsCatalogue) {
		MaterialAlertDialogBuilder(this)
			.setTitle(catalogue.name.ifEmpty { catalogue.url })
			.setMessage(R.string.opds_delete_confirm)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.delete) { _, _ -> viewModel.store.delete(catalogue.id) }
			.show()
	}

	private fun showEditDialog(existing: OpdsCatalogue?) {
		val binding = DialogOpdsCatalogueBinding.inflate(LayoutInflater.from(this))
		if (existing != null) {
			binding.editName.setText(existing.name)
			binding.editUrl.setText(existing.url)
			binding.editUsername.setText(existing.username)
			binding.editPassword.setText(existing.password)
		}
		// A password over plain http is the only case warned about, and only the first time it is typed
		val updateWarning = {
			binding.textViewWarning.isVisible = isInsecureWithPassword(
				binding.editUrl.text?.toString().orEmpty(),
				binding.editPassword.text?.toString().orEmpty(),
			)
		}
		val watcher = object : TextWatcher {
			override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
			override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
			override fun afterTextChanged(s: Editable?) = updateWarning()
		}
		binding.editUrl.addTextChangedListener(watcher)
		binding.editPassword.addTextChangedListener(watcher)
		updateWarning()

		val dialog = MaterialAlertDialogBuilder(this)
			.setTitle(if (existing == null) R.string.opds_add_catalogue else R.string.opds_edit_catalogue)
			.setView(binding.root)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.save, null)
			.create()
		dialog.setOnShowListener {
			// Set here so a bad address keeps the dialog open instead of closing it
			dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
				val url = normalizeUrl(binding.editUrl.text?.toString().orEmpty())
				if (url == null) {
					binding.layoutUrl.error = getString(R.string.opds_invalid_url)
					return@setOnClickListener
				}
				val name = binding.editName.text?.toString()?.trim().orEmpty()
				viewModel.store.save(
					OpdsCatalogue(
						id = existing?.id ?: viewModel.store.newId(),
						name = name.ifEmpty { url.toHttpUrlOrNull()?.host ?: url },
						url = url,
						username = binding.editUsername.text?.toString().orEmpty(),
						password = binding.editPassword.text?.toString().orEmpty(),
					),
				)
				dialog.dismiss()
			}
		}
		dialog.show()
	}

	private fun normalizeUrl(input: String): String? {
		val text = input.trim()
		val withScheme = if (text.contains("://")) text else "https://$text"
		return withScheme.toHttpUrlOrNull()?.toString()
	}

	private class Adapter(
		private val onOpen: (OpdsCatalogue) -> Unit,
		private val onEdit: (OpdsCatalogue) -> Unit,
		private val onRemove: (OpdsCatalogue) -> Unit,
	) : ListAdapter<OpdsCatalogue, Adapter.Holder>(Diff) {

		override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
			val binding = ItemOpdsCatalogueBinding.inflate(LayoutInflater.from(parent.context), parent, false)
			return Holder(binding).also { holder ->
				fun item(): OpdsCatalogue? = holder.bindingAdapterPosition.takeIf { it != RecyclerView.NO_POSITION }
					?.let { getItem(it) }
				binding.root.setOnClickListener { item()?.let(onOpen) }
				binding.buttonEdit.setOnClickListener { item()?.let(onEdit) }
				binding.buttonRemove.setOnClickListener { item()?.let(onRemove) }
			}
		}

		override fun onBindViewHolder(holder: Holder, position: Int) {
			val item = getItem(position)
			holder.binding.textViewTitle.text = item.name.ifEmpty { item.url }
			holder.binding.textViewSubtitle.text = item.url
		}

		class Holder(val binding: ItemOpdsCatalogueBinding) : RecyclerView.ViewHolder(binding.root)

		private object Diff : DiffUtil.ItemCallback<OpdsCatalogue>() {

			override fun areItemsTheSame(oldItem: OpdsCatalogue, newItem: OpdsCatalogue) = oldItem.id == newItem.id

			override fun areContentsTheSame(oldItem: OpdsCatalogue, newItem: OpdsCatalogue) =
				oldItem.name == newItem.name && oldItem.url == newItem.url &&
					oldItem.username == newItem.username && oldItem.password == newItem.password
		}
	}
}
