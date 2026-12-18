package com.auras.orbit.extensions

import com.lagradost.cloudstream3.MainAPI
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** Only primitive bounded diagnostics may cross the isolated worker boundary. */
internal object IsolatedProviderOperations {
    @JvmStatic
    fun search(provider: MainAPI, query: String): JSONArray = runBlocking {
        val items = provider.search(query, 1)?.items.orEmpty()
        require(items.size <= 32) { "Isolated search result budget exceeded" }
        JSONArray().apply {
            for (item in items) {
                val name = item.name
                require(name != null && name.length in 1..256)
                // No URLs, headers, provider objects, actions or executable payloads
                // are admitted into the host through this qualification path.
                put(JSONObject().put("name", name).put("type", item.type?.name.orEmpty()))
            }
        }
    }
}
