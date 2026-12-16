package com.kafi.iptv.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.kafi.iptv.data.model.TestReport
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.testStore: DataStore<Preferences> by preferencesDataStore(name = "kafi_test_history")

/** Persists the most recent [MAX] tester reports as JSON. */
class TestHistoryStore(context: Context) {

    private val store = context.applicationContext.testStore

    val history: Flow<List<TestReport>> = store.data.map { prefs ->
        decode(prefs[KEY_HISTORY])
    }

    suspend fun add(report: TestReport) {
        store.edit { prefs ->
            val current = decode(prefs[KEY_HISTORY])
            val updated = (listOf(report) + current).take(MAX)
            prefs[KEY_HISTORY] = encode(updated)
        }
    }

    suspend fun clear() {
        store.edit { it.remove(KEY_HISTORY) }
    }

    private fun encode(reports: List<TestReport>): String {
        val arr = JSONArray()
        reports.forEach { r ->
            arr.put(
                JSONObject().apply {
                    put("title", r.title)
                    put("success", r.success)
                    put("time", r.responseTimeMs ?: -1)
                    put("at", r.timestamp)
                    put("lines", JSONArray(r.lines))
                }
            )
        }
        return arr.toString()
    }

    private fun decode(raw: String?): List<TestReport> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val linesArr = o.optJSONArray("lines")
                TestReport(
                    title = o.optString("title"),
                    success = o.optBoolean("success"),
                    responseTimeMs = o.optLong("time").takeIf { it >= 0 },
                    timestamp = o.optLong("at"),
                    lines = (0 until (linesArr?.length() ?: 0))
                        .mapNotNull { linesArr?.optString(it) }
                )
            }
        }.getOrDefault(emptyList())
    }

    private companion object {
        const val MAX = 50
        val KEY_HISTORY = stringPreferencesKey("history_json")
    }
}