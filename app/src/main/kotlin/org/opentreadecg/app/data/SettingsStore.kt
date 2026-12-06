package org.opentreadecg.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.opentreadecg.app.model.AppSettings
import org.opentreadecg.core.ftms.InclineScaleProfile
import org.opentreadecg.core.workout.HrZoneConfig

class SettingsStore(private val dataStore: DataStore<Preferences>) {
    val settings: Flow<AppSettings> = dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map(::read)
        .distinctUntilChanged()

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        dataStore.edit { it.write(transform(read(it))) }
    }

    suspend fun setInclineProfile(address: String, profile: InclineScaleProfile) =
        update { it.copy(inclineProfiles = it.inclineProfiles + (address to profile)) }

    private fun read(prefs: Preferences): AppSettings {
        val defaults = AppSettings()
        return AppSettings(
            h10DeviceId = prefs[H10_ID],
            h10DeviceName = prefs[H10_NAME],
            ftmsAddress = prefs[FTMS_ADDRESS],
            ftmsName = prefs[FTMS_NAME],
            inclineProfiles = prefs[INCLINE_PROFILES]
                ?.let { runCatching { Json.decodeFromString(profilesSerializer, it) }.getOrNull() }
                ?: defaults.inclineProfiles,
            hrZones = runCatching {
                HrZoneConfig(prefs[LT1] ?: defaults.hrZones.lt1Bpm, prefs[LT2] ?: defaults.hrZones.lt2Bpm)
            }.getOrDefault(defaults.hrZones),
            autoLapEnabled = prefs[AUTO_LAP] ?: defaults.autoLapEnabled,
            autoLapDistanceM = prefs[AUTO_LAP_DISTANCE]?.takeIf { it.isFinite() && it > 0 }
                ?: defaults.autoLapDistanceM,
            ecgSafTreeUri = prefs[ECG_TREE],
            ecgSafFolderLabel = prefs[ECG_LABEL],
            fitSafTreeUri = prefs[FIT_TREE],
            fitSafFolderLabel = prefs[FIT_LABEL],
            autoExportOnFinish = prefs[AUTO_EXPORT] ?: defaults.autoExportOnFinish,
            diagnosticLoggingEnabled = prefs[DIAGNOSTICS] ?: defaults.diagnosticLoggingEnabled,
            disclaimerAccepted = prefs[DISCLAIMER] ?: defaults.disclaimerAccepted,
        )
    }

    private fun MutablePreferences.write(settings: AppSettings) {
        setOrRemove(H10_ID, settings.h10DeviceId)
        setOrRemove(H10_NAME, settings.h10DeviceName)
        setOrRemove(FTMS_ADDRESS, settings.ftmsAddress)
        setOrRemove(FTMS_NAME, settings.ftmsName)
        this[INCLINE_PROFILES] = Json.encodeToString(profilesSerializer, settings.inclineProfiles)
        this[LT1] = settings.hrZones.lt1Bpm
        this[LT2] = settings.hrZones.lt2Bpm
        this[AUTO_LAP] = settings.autoLapEnabled
        this[AUTO_LAP_DISTANCE] = settings.autoLapDistanceM
        setOrRemove(ECG_TREE, settings.ecgSafTreeUri)
        setOrRemove(ECG_LABEL, settings.ecgSafFolderLabel)
        setOrRemove(FIT_TREE, settings.fitSafTreeUri)
        setOrRemove(FIT_LABEL, settings.fitSafFolderLabel)
        this[AUTO_EXPORT] = settings.autoExportOnFinish
        this[DIAGNOSTICS] = settings.diagnosticLoggingEnabled
        this[DISCLAIMER] = settings.disclaimerAccepted
    }

    private fun MutablePreferences.setOrRemove(key: Preferences.Key<String>, value: String?) {
        if (value == null) remove(key) else this[key] = value
    }

    companion object {
        fun create(context: Context, scope: CoroutineScope) = SettingsStore(
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                scope = scope,
                produceFile = { context.preferencesDataStoreFile("settings") },
            ),
        )

        private val profilesSerializer = MapSerializer(String.serializer(), InclineScaleProfile.serializer())
        private val H10_ID = stringPreferencesKey("h10_id")
        private val H10_NAME = stringPreferencesKey("h10_name")
        private val FTMS_ADDRESS = stringPreferencesKey("ftms_address")
        private val FTMS_NAME = stringPreferencesKey("ftms_name")
        private val INCLINE_PROFILES = stringPreferencesKey("incline_profiles")
        private val LT1 = intPreferencesKey("lt1_bpm")
        private val LT2 = intPreferencesKey("lt2_bpm")
        private val AUTO_LAP = booleanPreferencesKey("auto_lap")
        private val AUTO_LAP_DISTANCE = doublePreferencesKey("auto_lap_distance_m")
        private val ECG_TREE = stringPreferencesKey("ecg_saf_tree")
        private val ECG_LABEL = stringPreferencesKey("ecg_saf_label")
        private val FIT_TREE = stringPreferencesKey("fit_saf_tree")
        private val FIT_LABEL = stringPreferencesKey("fit_saf_label")
        private val AUTO_EXPORT = booleanPreferencesKey("auto_export")
        private val DIAGNOSTICS = booleanPreferencesKey("diagnostics")
        private val DISCLAIMER = booleanPreferencesKey("disclaimer_accepted")
    }
}
