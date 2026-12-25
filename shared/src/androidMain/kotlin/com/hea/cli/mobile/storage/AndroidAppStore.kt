package com.hea.cli.mobile.storage

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.hea.cli.mobile.app.*
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.ProtocolFailure
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.mobilePreferences by preferencesDataStore(name = "hea_client_app")

/** One process-wide DataStore instance. Account credentials/business records never enter it. */
class AndroidAppStore(context: Context) : AppStore {
    private val data = context.applicationContext.mobilePreferences
    private val key = stringPreferencesKey("app_state")
    override suspend fun load(): Outcome<AppState> = androidIo { decode(data.data.first()[key]) }
    fun observe() = data.data.map { decode(it[key]) }
    override suspend fun save(state: AppState, expectedRevision: Long): Outcome<AppState> {
        var saved: AppState? = null
        val result = androidIo {
            data.edit { values ->
                val current = decode(values[key])
                if (current.revision == expectedRevision) {
                    saved = state.copy(revision = Math.addExact(expectedRevision, 1))
                    values[key] = encode(requireNotNull(saved)).toString()
                }
            }
        }
        return when (result) {
            is Outcome.Failure -> result
            is Outcome.Success -> saved?.let { Outcome.Success(it) } ?: Outcome.Failure(ProtocolFailure.Conflict)
        }
    }
    private fun encode(state: AppState): JSONObject = JSONObject()
        .put("appearance", state.appearance.name)
        .put("miniTestUpdates", state.miniTestUpdates)
        .put("mainSource", state.mainSource).put("testSource", state.testSource)
        .put("sourceGeneration", state.sourceGeneration)
        .put("schema", state.schemaVersion).put("revision", state.revision)
        .put("locale", state.localeTag).put("onboarding", state.onboardingCompleted)
        .put("consent", JSONObject().put("version", state.consent.version).put("accepted", state.consent.accepted)).put("update", with(state.update) {
            JSONObject().put("checked", lastCheckedAtEpochMillis).put("version", availableVersion)
                .put("build", availableBuild).put("ignored", ignoredVersion).put("ignoredUntil", ignoredUntilEpochMillis)
                .put("updatePlan", updatePlan).put("next", nextCheckAtEpochMillis).put("failed", lastFailureAtEpochMillis).put("code", failureCode)
        })
    private fun decode(value: String?): AppState {
        if (value == null) return AppState()
        val json = JSONObject(value)
        check(json.getInt("schema") == 1) { "unsupported app state schema" }
        val consent = json.optJSONObject("consent")?.let { ConsentState(it.getString("version"), it.getBoolean("accepted")) }
            ?: json.optJSONArray("consent")?.let { rows -> legacyConsent((0 until rows.length()).associate { index ->
                val row = rows.getJSONObject(index)
                LegalDocument.valueOf(row.getString("document")) to row.getString("version")
            }) } ?: ConsentState()
        val update = json.getJSONObject("update")
        return AppState(json.getLong("revision"), json.getInt("schema"), json.stringOrNull("locale"), json.getBoolean("onboarding"),
            consent, UpdateCheckState(update.longOrNull("checked"), update.stringOrNull("version"), update.longOrNull("build")?.toInt(),
                update.stringOrNull("ignored"), update.longOrNull("ignoredUntil"), update.stringOrNull("updatePlan"),
                update.longOrNull("next"), update.longOrNull("failed"), update.stringOrNull("code")),
            Appearance.valueOf(json.optString("appearance", Appearance.SYSTEM.name)), json.optBoolean("miniTestUpdates", false),
            json.optString("mainSource", "auto"), json.optString("testSource", "auto"), json.optLong("sourceGeneration", 0))
    }
}

internal fun JSONObject.stringOrNull(key: String): String? = if (isNull(key)) null else getString(key)
internal fun JSONObject.longOrNull(key: String): Long? = if (isNull(key)) null else getLong(key)
