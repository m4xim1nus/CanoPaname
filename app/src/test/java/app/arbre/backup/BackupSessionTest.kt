package app.arbre.backup

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.FileNotFoundException

class BackupSessionTest {

    private val session = BackupSession(CoroutineScope(Dispatchers.Unconfined))

    @Test
    fun le_resultat_attend_d_etre_vu() {
        val result = CompletableDeferred<String>()
        session.start(BackupTask.IMPORT) { result.await() }
        assertEquals(BackupState.Running(BackupTask.IMPORT), session.state.value)

        result.complete("2 ajoutées")
        val finished = BackupState.Finished("2 ajoutées")
        assertEquals(finished, session.state.value)

        session.acknowledge(finished)
        assertEquals(BackupState.Idle, session.state.value)
    }

    @Test
    fun une_seule_tache_a_la_fois() {
        session.start(BackupTask.IMPORT) { CompletableDeferred<String>().await() }
        session.start(BackupTask.EXPORT) { "jamais" }
        assertEquals(BackupState.Running(BackupTask.IMPORT), session.state.value)
    }

    @Test
    fun une_exception_devient_un_message() {
        session.start(BackupTask.IMPORT) { throw FileNotFoundException("fichier retiré") }
        assertEquals(BackupState.Finished("Échec de l'import, réessaie"), session.state.value)
    }

    @Test
    fun acquitter_un_ancien_resultat_n_efface_pas_la_tache_suivante() {
        session.start(BackupTask.EXPORT) { "exportée" }
        session.start(BackupTask.IMPORT) { CompletableDeferred<String>().await() }
        session.acknowledge(BackupState.Finished("exportée"))
        assertEquals(BackupState.Running(BackupTask.IMPORT), session.state.value)
    }

    @Test
    fun message_d_import_accorde_au_nombre() {
        assertEquals("1 ajoutée, 0 déjà présente", ImportResult.Success(1, 0, 0).message())
        assertEquals(
            "3 ajoutées, 2 déjà présentes, 2 photos manquantes",
            ImportResult.Success(3, 2, 2).message(),
        )
        assertEquals("0 ajoutée, 2 déjà présentes, 1 photo manquante", ImportResult.Success(0, 2, 1).message())
    }
}
