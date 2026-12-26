package app.arbre.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class DatasetSyncTest {

    private fun arbre(id: Long, espece: String = "robur") = ArbreEntity(
        id = id, genre = "Quercus", espece = espece, varieteCultivar = null, nomCommun = null,
        hauteurM = null, circonferenceCm = null, remarquable = false, adresse = null,
        latitude = 48.85, longitude = 2.35,
    )

    /** Applique le diff à une table simulée et renvoie son contenu final. */
    private fun sync(
        installed: List<ArbreEntity>,
        shipped: List<ArbreEntity>,
        captured: Set<Long> = emptySet(),
    ): Pair<List<ArbreEntity>, DatasetDiff> {
        val table = installed.associateBy { it.id }.toSortedMap()
        val diff = diffArbres(
            installed.iterator(), shipped.iterator(), captured,
            upsert = { table[it.id] = it }, delete = { table.remove(it) },
        )
        return table.values.toList() to diff
    }

    @Test fun `identical datasets write nothing`() {
        val rows = listOf(arbre(1), arbre(2))
        assertEquals(rows to DatasetDiff(0, 0, 0), sync(rows, rows))
    }

    @Test fun `adds updates and deletes`() {
        val shipped = listOf(arbre(0), arbre(2, "ilex"), arbre(3), arbre(9))
        val (table, diff) = sync(listOf(arbre(1), arbre(2), arbre(3), arbre(4)), shipped)
        assertEquals(shipped, table)
        assertEquals(DatasetDiff(upserts = 3, deletes = 2, keptCaptured = 0), diff)
    }

    @Test fun `captured tree gone from the dataset is kept`() {
        val (table, diff) = sync(listOf(arbre(1), arbre(2)), listOf(arbre(2)), captured = setOf(1L))
        assertEquals(listOf(arbre(1), arbre(2)), table)
        assertEquals(DatasetDiff(0, 0, keptCaptured = 1), diff)
    }

    @Test fun `sub-decimetre coordinate noise is ignored but real moves are not`() {
        val old = arbre(1)
        assertEquals(0, sync(listOf(old), listOf(old.copy(latitude = old.latitude + 1e-8))).second.upserts)
        assertEquals(1, sync(listOf(old), listOf(old.copy(latitude = old.latitude + 1e-4))).second.upserts)
    }

    @Test fun `captured tree keeps the measures that earned its badges`() {
        val old = arbre(1).copy(hauteurM = 31, circonferenceCm = 425, adresse = "avant")
        val new = old.copy(hauteurM = 22, circonferenceCm = 62, adresse = "après")
        assertEquals(listOf(old.copy(adresse = "après")), sync(listOf(old), listOf(new), captured = setOf(1L)).first)
        assertEquals(listOf(new), sync(listOf(old), listOf(new)).first)
        // Une mesure absente à la capture se complète.
        val unknown = old.copy(hauteurM = null, circonferenceCm = null)
        assertEquals(listOf(new), sync(listOf(unknown), listOf(new), captured = setOf(1L)).first)
    }

    @Test fun `empty sides`() {
        assertEquals(listOf(arbre(5)), sync(emptyList(), listOf(arbre(5))).first)
        assertEquals(emptyList<ArbreEntity>(), sync(listOf(arbre(5)), emptyList()).first)
    }

    // Si ce test casse : l'asset DB a changé sans son empreinte, les
    // téléphones déjà installés ne verraient jamais le nouveau dataset.
    @Test fun `dataset version matches the shipped database`() {
        val assets = File("src/main/assets")
        val digest = MessageDigest.getInstance("SHA-256")
        File(assets, ARBRES_DB_ASSET).inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        assertEquals(sha, File(assets, DATASET_VERSION_ASSET).readText().trim())
    }
}
