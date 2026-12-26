package app.arbre.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Rejoue la vie d'un téléphone déjà installé : base copiée de l'asset, puis
 * vieillie à la main, puis rouverte par une app au dataset plus récent.
 */
@RunWith(AndroidJUnit4::class)
class DatasetSyncDeviceTest {

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    @Before @After fun clean() {
        ctx.deleteDatabase(DB_NAME)
    }

    @Test
    fun staleDatabaseIsRealignedAndCapturesSurvive() {
        val fresh = open()
        val total = fresh.long("SELECT COUNT(*) FROM arbre")
        val checksum = fresh.long(CHECKSUM)
        fresh.openHelper.writableDatabase.apply {
            execSQL("DELETE FROM arbre WHERE id % 100 = 0")
            execSQL("UPDATE arbre SET espece = 'ancienne', hauteurM = NULL WHERE id % 100 = 1")
            execSQL(
                "INSERT INTO arbre (id, genre, espece, remarquable, latitude, longitude) VALUES " +
                    "(-1, 'Disparu', 'capturé', 0, 48.8, 2.3), (-2, 'Disparu', 'jamais vu', 0, 48.8, 2.3)"
            )
            execSQL(
                "INSERT INTO capture (arbreId, speciesIndex, remarquable, timestamp, " +
                    "latitudeDevice, longitudeDevice, photoPath, season) " +
                    "VALUES (-1, 5, 0, 1700000000000, 48.8, 2.3, 'a.jpg', 0)"
            )
            execSQL("UPDATE dataset_version SET version = 'ancienne'")
        }
        fresh.close()

        val synced = open()
        assertEquals(0L, synced.long("SELECT COUNT(*) FROM arbre WHERE id = -2"))
        assertEquals(1L, synced.long("SELECT COUNT(*) FROM arbre WHERE id = -1"))
        assertEquals(1L, synced.long("SELECT COUNT(*) FROM capture WHERE photoPath = 'a.jpg'"))
        assertEquals(total + 1, synced.long("SELECT COUNT(*) FROM arbre"))
        assertEquals(checksum, synced.long(CHECKSUM))
        synced.close()
    }

    private fun open() = ArbreDatabase.build(ctx, DB_NAME)

    private fun ArbreDatabase.long(sql: String): Long =
        openHelper.writableDatabase.query(sql).use { c -> c.moveToFirst(); c.getLong(0) }

    private companion object {
        const val DB_NAME = "dataset-sync-test.db"

        // Sensible à toute différence de contenu ; ignore l'arbre conservé.
        const val CHECKSUM = "SELECT SUM(id % 1000003 * (length(genre) + 7 * length(espece) " +
            "+ 13 * ifnull(hauteurM, -1) + 17 * ifnull(circonferenceCm, -1) + 19 * length(ifnull(adresse, 'x')))) " +
            "FROM arbre WHERE id > 0"
    }
}
