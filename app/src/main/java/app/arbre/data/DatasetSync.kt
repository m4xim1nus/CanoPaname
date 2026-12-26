package app.arbre.data

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import android.util.Log
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteStatement
import java.io.File
import kotlin.math.abs

private const val TAG = "DatasetSync"

internal const val ARBRES_DB_ASSET = "databases/arbres-paris.db"
internal const val DATASET_VERSION_ASSET = "databases/dataset-version.txt"

private const val PAGE_SIZE = 5_000
private const val COPY_PREFIX = "arbres-sync-"

// Liste explicite : l'asset reste en v1, la base installée a suivi les
// migrations — un `SELECT *` dépendrait de l'ordre des colonnes.
private const val ARBRE_COLUMNS =
    "id, genre, espece, varieteCultivar, nomCommun, hauteurM, circonferenceCm, " +
        "remarquable, adresse, latitude, longitude"

internal data class DatasetDiff(val upserts: Int, val deletes: Int, val keptCaptured: Int)

/**
 * Compare deux jeux d'arbres **triés par id croissant** et émet le minimum
 * d'écritures pour passer de [installed] à [shipped]. Un arbre disparu
 * d'OpenData mais présent dans [capturedIds] est conservé, et un arbre capturé
 * garde les mesures sous lesquelles il a été capturé : les badges de mesure
 * (Géant, Bonsaï…) sont recalculés à la volée, un refresh ne doit pas les
 * reverrouiller. Pur, testé en JVM.
 */
internal fun diffArbres(
    installed: Iterator<ArbreEntity>,
    shipped: Iterator<ArbreEntity>,
    capturedIds: Set<Long>,
    upsert: (ArbreEntity) -> Unit,
    delete: (Long) -> Unit,
): DatasetDiff {
    var upserts = 0
    var deletes = 0
    var kept = 0
    var old = installed.nextOrNull()
    var new = shipped.nextOrNull()
    while (old != null || new != null) {
        val oldId = old?.id ?: Long.MAX_VALUE
        val newId = new?.id ?: Long.MAX_VALUE
        if (old != null && (new == null || oldId < newId)) {
            if (oldId in capturedIds) kept++ else { delete(oldId); deletes++ }
            old = installed.nextOrNull()
        } else if (new != null) {
            val current = old?.takeIf { oldId == newId }
            val target = if (current != null && newId in capturedIds) {
                new.copy(
                    hauteurM = current.hauteurM ?: new.hauteurM,
                    circonferenceCm = current.circonferenceCm ?: new.circonferenceCm,
                )
            } else {
                new
            }
            if (current == null || !current.sameAs(target)) { upsert(target); upserts++ }
            if (oldId == newId) old = installed.nextOrNull()
            new = shipped.nextOrNull()
        }
    }
    return DatasetDiff(upserts, deletes, kept)
}

// ~10 cm. OpenData recalcule ses coordonnées à chaque publication : ~99 % des
// arbres bougent de < 1 mm, les réécrire tous coûterait ~10 s pour rien.
private const val COORD_NOISE_DEG = 1e-6

private fun ArbreEntity.sameAs(other: ArbreEntity): Boolean =
    abs(latitude - other.latitude) < COORD_NOISE_DEG &&
        abs(longitude - other.longitude) < COORD_NOISE_DEG &&
        copy(latitude = other.latitude, longitude = other.longitude) == other

private fun <T> Iterator<T>.nextOrNull(): T? = if (hasNext()) next() else null

/**
 * Aligne la table `arbre` sur l'asset embarqué quand l'APK apporte un dataset
 * plus récent. Indispensable : `createFromAsset` ne copie l'asset QUE si la
 * base n'existe pas encore — sans ceci, une mise à jour de l'app rafraîchit le
 * GeoJSON (carte) mais jamais Room, et les nouveaux pins ne s'ouvrent pas.
 *
 * - **Quand** : `onOpen`, donc après les migrations (schéma à jour) et sur le
 *   thread de fond qui ouvre la base (`ArbresApp.onCreate`) ; les requêtes
 *   attendent derrière, d'où les `withContext(IO)` des repositories. Coût
 *   payé une fois par changement de dataset (~secondes, sous le splash).
 * - **Marqueur** : table `dataset_version` hors entités Room (le schemaCheck
 *   ignore les tables qu'il ne connaît pas), écrite dans la même transaction
 *   que les données. Install neuve : posé dès la copie de l'asset, zéro diff.
 * - **Échec** (disque plein…) : rollback + log, l'app tourne sur l'ancien
 *   dataset et retente au lancement suivant. `capture` n'est jamais écrite.
 * - Pas d'`ATTACH` : il désactive le WAL et exige de ne pas être en transaction.
 *
 * `dataset-version.txt` = SHA-256 de l'asset DB, écrit par
 * `tools/build_dataset.py` et vérifié par `DatasetSyncTest`.
 */
internal class DatasetSync(private val context: Context) {

    /** À passer à `createFromAsset` : la copie fraîche est à jour par définition. */
    val prepackagedCallback = object : RoomDatabase.PrepackagedDatabaseCallback() {
        override fun onOpenPrepackagedDatabase(db: SupportSQLiteDatabase) {
            writeVersion(db, shippedVersion())
        }
    }

    val openCallback = object : RoomDatabase.Callback() {
        override fun onOpen(db: SupportSQLiteDatabase) {
            try {
                val version = shippedVersion()
                if (installedVersion(db) != version) sync(db, version)
            } catch (e: Exception) {
                Log.e(TAG, "Synchronisation du dataset échouée, nouvel essai au prochain lancement", e)
            }
        }
    }

    private fun shippedVersion(): String =
        context.assets.open(DATASET_VERSION_ASSET).bufferedReader().use { it.readText().trim() }

    private fun installedVersion(db: SupportSQLiteDatabase): String? {
        db.execSQL("CREATE TABLE IF NOT EXISTS dataset_version (version TEXT NOT NULL)")
        return db.query("SELECT version FROM dataset_version LIMIT 1").use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }

    private fun writeVersion(db: SupportSQLiteDatabase, version: String) {
        db.execSQL("CREATE TABLE IF NOT EXISTS dataset_version (version TEXT NOT NULL)")
        db.execSQL("DELETE FROM dataset_version")
        db.execSQL("INSERT INTO dataset_version (version) VALUES (?)", arrayOf<Any>(version))
    }

    private fun sync(db: SupportSQLiteDatabase, version: String) {
        val t0 = SystemClock.elapsedRealtime()
        // Reste d'une synchro tuée en route (31 Mo).
        context.cacheDir.listFiles { f -> f.name.startsWith(COPY_PREFIX) }?.forEach { it.delete() }
        val copy = File.createTempFile(COPY_PREFIX, ".db", context.cacheDir)
        try {
            context.assets.open(ARBRES_DB_ASSET).use { input ->
                copy.outputStream().use { input.copyTo(it) }
            }
            val flags = SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            val diff = SQLiteDatabase.openDatabase(copy.path, null, flags).use { shipped ->
                db.beginTransaction()
                try {
                    val diff = applyDiff(db, shipped)
                    writeVersion(db, version)
                    db.setTransactionSuccessful()
                    diff
                } finally {
                    db.endTransaction()
                }
            }
            Log.i(TAG, "Dataset synchronisé en ${SystemClock.elapsedRealtime() - t0} ms : $diff")
        } finally {
            copy.delete()
        }
    }

    private fun applyDiff(db: SupportSQLiteDatabase, shipped: SQLiteDatabase): DatasetDiff {
        val capturedIds = db.query("SELECT DISTINCT arbreId FROM capture").use { c ->
            buildSet { while (c.moveToNext()) add(c.getLong(0)) }
        }
        val placeholders = ARBRE_COLUMNS.split(',').joinToString(",") { "?" }
        db.compileStatement("INSERT OR REPLACE INTO arbre ($ARBRE_COLUMNS) VALUES ($placeholders)").use { insert ->
            db.compileStatement("DELETE FROM arbre WHERE id = ?").use { delete ->
                return diffArbres(
                    installed = pagedArbres { after -> db.query(pageSql(after)) },
                    shipped = pagedArbres { after -> shipped.rawQuery(pageSql(after), null) },
                    capturedIds = capturedIds,
                    upsert = { insert.bindArbre(it); insert.executeInsert() },
                    delete = { delete.bindLong(1, it); delete.executeUpdateDelete() },
                )
            }
        }
    }

    private fun pageSql(after: Long) =
        "SELECT $ARBRE_COLUMNS FROM arbre WHERE id > $after ORDER BY id LIMIT $PAGE_SIZE"

    // Pagination par clé plutôt qu'un curseur géant : le CursorWindow (2 Mo)
    // rejouerait la requête depuis le début à chaque re-remplissage. Reste
    // correcte pendant qu'on écrit : le diff n'insère que des ids inférieurs à
    // la tête de lecture.
    private fun pagedArbres(page: (after: Long) -> Cursor): Iterator<ArbreEntity> = iterator {
        var after = Long.MIN_VALUE
        while (true) {
            val rows = page(after).use { c ->
                buildList(c.count) { while (c.moveToNext()) add(c.toArbreEntity()) }
            }
            yieldAll(rows)
            if (rows.size < PAGE_SIZE) break
            after = rows.last().id
        }
    }
}

private fun Cursor.toArbreEntity() = ArbreEntity(
    id = getLong(0),
    genre = getString(1),
    espece = getString(2),
    varieteCultivar = getString(3),
    nomCommun = getString(4),
    hauteurM = if (isNull(5)) null else getInt(5),
    circonferenceCm = if (isNull(6)) null else getInt(6),
    remarquable = getInt(7) != 0,
    adresse = getString(8),
    latitude = getDouble(9),
    longitude = getDouble(10),
)

private fun SupportSQLiteStatement.bindArbre(a: ArbreEntity) {
    clearBindings()
    bindLong(1, a.id)
    bindString(2, a.genre)
    bindString(3, a.espece)
    a.varieteCultivar?.let { bindString(4, it) }
    a.nomCommun?.let { bindString(5, it) }
    a.hauteurM?.let { bindLong(6, it.toLong()) }
    a.circonferenceCm?.let { bindLong(7, it.toLong()) }
    bindLong(8, if (a.remarquable) 1L else 0L)
    a.adresse?.let { bindString(9, it) }
    bindDouble(10, a.latitude)
    bindDouble(11, a.longitude)
}
