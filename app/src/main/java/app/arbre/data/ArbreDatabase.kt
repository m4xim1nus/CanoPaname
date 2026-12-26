package app.arbre.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [ArbreEntity::class, CaptureEntity::class],
    version = 4,
    exportSchema = true,
)
abstract class ArbreDatabase : RoomDatabase() {

    abstract fun arbreDao(): ArbreDao
    abstract fun captureDao(): CaptureDao

    companion object {
        @Volatile
        private var INSTANCE: ArbreDatabase? = null

        // L'asset DB ship en v1 (table `arbre` seule) ; Room exécute cette
        // migration à la 1re ouverture pour créer `capture`. Le DDL DOIT
        // matcher exactement ce que Room génère pour `CaptureEntity` —
        // toute divergence fait crasher le schemaCheck au runtime.
        internal val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `capture` (
                      `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                      `arbreId` INTEGER NOT NULL,
                      `speciesIndex` INTEGER NOT NULL,
                      `remarquable` INTEGER NOT NULL,
                      `timestamp` INTEGER NOT NULL,
                      `latitudeDevice` REAL NOT NULL,
                      `longitudeDevice` REAL NOT NULL,
                      `photoPath` TEXT NOT NULL,
                      `season` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_capture_arbreId` " +
                        "ON `capture` (`arbreId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_capture_speciesIndex` " +
                        "ON `capture` (`speciesIndex`)"
                )
            }
        }

        // Avant v3, `capture.photoPath` stockait un chemin absolu — fragile
        // (cassé par device-transfer, multi-user, debug↔release). Rewrite
        // chaque row en basename pur ; le chemin absolu est reconstitué à la
        // lecture par `Capture.resolvedFile(context)`. Diff sémantique, pas
        // structurelle, donc aucun DDL. Idempotent.
        internal val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val rewrites = mutableListOf<Pair<Long, String>>()
                db.query("SELECT id, photoPath FROM capture").use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        val path = c.getString(1)
                        val basename = path.substringAfterLast('/')
                        if (basename != path) rewrites += id to basename
                    }
                }
                val stmt = db.compileStatement("UPDATE capture SET photoPath = ? WHERE id = ?")
                rewrites.forEach { (id, basename) ->
                    stmt.bindString(1, basename)
                    stmt.bindLong(2, id)
                    stmt.executeUpdateDelete()
                    stmt.clearBindings()
                }
            }
        }

        // Variantes (cf. `Variante`) : 0 pour les photos d'avant. Leur taille est
        // inscrite ensuite par `CaptureRepository.reconnaitreTailles`.
        internal val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `capture` ADD COLUMN `variants` INTEGER NOT NULL DEFAULT 0")
            }
        }

        internal val ALL_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)

        fun get(context: Context): ArbreDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: build(context.applicationContext, "arbres-paris.db")
                .also { INSTANCE = it }
        }

        internal fun build(context: Context, name: String): ArbreDatabase {
            // `createFromAsset` ne sert qu'à l'install neuve ; les refresh du
            // dataset passent par `DatasetSync` (cf. sa doc).
            val datasetSync = DatasetSync(context)
            return Room.databaseBuilder(context, ArbreDatabase::class.java, name)
                .createFromAsset(ARBRES_DB_ASSET, datasetSync.prepackagedCallback)
                .addMigrations(*ALL_MIGRATIONS)
                .addCallback(datasetSync.openCallback)
                .build()
        }
    }
}
