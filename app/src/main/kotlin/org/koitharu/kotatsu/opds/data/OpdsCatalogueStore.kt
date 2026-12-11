package org.koitharu.kotatsu.opds.data

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Saved catalogues, in their own preferences file. They carry passwords, so the file is excluded from the platform
 * backup (`backup_rules.xml`, `backup_content.xml`) and is not part of AppSettings, which the app's own backup copies.
 */
@Singleton
class OpdsCatalogueStore @Inject constructor(
	@ApplicationContext context: Context,
) {

	private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
	private val state = MutableStateFlow(read())

	val catalogues: StateFlow<List<OpdsCatalogue>>
		get() = state

	fun get(id: String): OpdsCatalogue? = state.value.firstOrNull { it.id == id }

	/** Adds a new catalogue, or replaces the one with the same id. */
	@Synchronized
	fun save(catalogue: OpdsCatalogue) {
		val list = state.value.toMutableList()
		val index = list.indexOfFirst { it.id == catalogue.id }
		if (index >= 0) list[index] = catalogue else list += catalogue
		write(list)
	}

	@Synchronized
	fun delete(id: String) {
		write(state.value.filterNot { it.id == id })
	}

	fun newId(): String = UUID.randomUUID().toString()

	private fun write(list: List<OpdsCatalogue>) {
		val array = JSONArray()
		for (c in list) {
			array.put(
				JSONObject()
					.put("id", c.id)
					.put("name", c.name)
					.put("url", c.url)
					.put("username", c.username)
					.put("password", c.password),
			)
		}
		prefs.edit().putString(KEY_LIST, array.toString()).apply()
		state.value = list
	}

	private fun read(): List<OpdsCatalogue> = try {
		val array = JSONArray(prefs.getString(KEY_LIST, null) ?: "[]")
		List(array.length()) { i ->
			val o = array.getJSONObject(i)
			OpdsCatalogue(
				id = o.getString("id"),
				name = o.optString("name"),
				url = o.getString("url"),
				username = o.optString("username"),
				password = o.optString("password"),
			)
		}
	} catch (e: Exception) {
		emptyList()
	}

	private companion object {

		const val PREFS_NAME = "opds_catalogues"
		const val KEY_LIST = "list"
	}
}
