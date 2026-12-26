package app.arbre.backup

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class BackupTask { EXPORT, IMPORT }

sealed interface BackupState {
    data object Idle : BackupState
    data class Running(val task: BackupTask) : BackupState

    /** Terminé, résultat pas encore vu : reste là jusqu'à [BackupSession.acknowledge]. */
    data class Finished(val message: String) : BackupState
}

/**
 * Export ou import en cours, porté par `ArbresApp` : le travail tourne dans
 * [scope] (l'`appScope`) et aboutit même si on quitte le Profil. Son résultat
 * attend le retour sur l'écran. Une seule tâche à la fois.
 */
class BackupSession(private val scope: CoroutineScope) {

    private val _state = MutableStateFlow<BackupState>(BackupState.Idle)
    val state: StateFlow<BackupState> = _state.asStateFlow()

    /** Main thread. [work] rend le message à afficher ; sans effet si une tâche tourne déjà. */
    fun start(task: BackupTask, work: suspend () -> String) {
        if (_state.value is BackupState.Running) return
        _state.value = BackupState.Running(task)
        scope.launch {
            val message = try {
                work()
            } catch (e: CancellationException) {
                _state.value = BackupState.Idle
                throw e
            } catch (t: Throwable) {
                // Fichier retiré entre-temps, base en erreur… Dans l'appScope,
                // une exception non rattrapée fermerait l'app.
                Log.e("BackupSession", "$task en échec", t)
                if (task == BackupTask.EXPORT) "Échec de l'export" else "Échec de l'import, réessaie"
            }
            _state.value = BackupState.Finished(message)
        }
    }

    /** À appeler une fois [seen] affiché ; sans effet si une autre tâche a démarré depuis. */
    fun acknowledge(seen: BackupState.Finished) {
        _state.compareAndSet(seen, BackupState.Idle)
    }
}

internal fun ExportResult.message(): String = when (this) {
    is ExportResult.Success -> "Sauvegarde exportée ($captureCount captures)"
    is ExportResult.Failure -> "Échec de l'export"
}

internal fun ImportResult.message(): String = when (this) {
    is ImportResult.Success -> buildString {
        append("$imported ajoutée${if (imported > 1) "s" else ""}, ")
        append("$skipped déjà présente${if (skipped > 1) "s" else ""}")
        if (photosMissing > 0) {
            val s = if (photosMissing > 1) "s" else ""
            append(", $photosMissing photo$s manquante$s")
        }
    }
    is ImportResult.Failure -> when (reason) {
        ImportError.CORRUPT_ZIP -> "Fichier illisible"
        ImportError.META_MISSING -> "meta.json absent — fichier non reconnu"
        ImportError.CAPTURES_MISSING -> "captures.json absent — fichier non reconnu"
        ImportError.SCHEMA_TOO_NEW -> "Sauvegarde créée avec une version plus récente de l'app"
        ImportError.TOO_LARGE -> "Fichier anormal, refusé"
        ImportError.NO_SPACE -> "Pas assez de place sur le téléphone"
        ImportError.IO_ERROR -> "Erreur de lecture, réessaie"
    }
}
