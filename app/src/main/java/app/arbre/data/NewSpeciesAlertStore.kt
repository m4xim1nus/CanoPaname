package app.arbre.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.huntAlertsDataStore: DataStore<Preferences> by preferencesDataStore("hunt_alerts")

private val NEW_SPECIES_ENABLED_KEY = booleanPreferencesKey("new_species_enabled")

/**
 * Flag persistant de l'alerte « espèce nouvelle en chemin » de la chasse
 * audio : ON par défaut, basculé par le toggle du `HuntPanel`, lu par
 * `HuntAudioService` au moment d'arbitrer une annonce. OFF ne coupe que
 * l'alerte espèce — le guidage remarquable continue seul. Persisté
 * cross-session — modelé sur [RadarObscureStore].
 */
class NewSpeciesAlertStore(private val context: Context) {

    val enabled: Flow<Boolean> = context.huntAlertsDataStore.data
        .map { prefs -> prefs[NEW_SPECIES_ENABLED_KEY] ?: true }

    suspend fun toggle() {
        context.huntAlertsDataStore.edit { prefs ->
            prefs[NEW_SPECIES_ENABLED_KEY] = !(prefs[NEW_SPECIES_ENABLED_KEY] ?: true)
        }
    }
}
