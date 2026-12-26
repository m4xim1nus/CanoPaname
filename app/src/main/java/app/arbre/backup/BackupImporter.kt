package app.arbre.backup

import android.content.Context
import android.net.Uri
import android.util.Log
import app.arbre.data.CaptureDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

private const val TAG = "BackupImporter"

// Caps anti-zipbomb. Une entrée tient en mémoire (~500 Ko par photo), donc
// plafond dur. Le total, lui, part sur disque au fil de l'eau et n'est borné
// que par l'espace libre : l'export n'ayant pas de limite, un plafond fixe
// rendrait une grosse sauvegarde impossible à restaurer.
internal const val MAX_ENTRY_BYTES = 10L * 1024 * 1024
internal const val MAX_ENTRY_COUNT = 100_000
private const val FREE_SPACE_RESERVE_BYTES = 50L * 1024 * 1024

// Magic JPEG SOI — suffit à rejeter un .jpg renommé. Pas une validation
// complète, BitmapFactory rattrapera la corruption au décodage.
private val JPEG_MAGIC = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())

private class BackupTooLargeException(message: String) : IOException(message)
private class NoSpaceException(message: String) : IOException(message)

enum class ImportError {
    CORRUPT_ZIP,
    META_MISSING,
    CAPTURES_MISSING,
    SCHEMA_TOO_NEW,
    TOO_LARGE,
    NO_SPACE,
    IO_ERROR,
}

sealed class ImportResult {
    data class Success(
        val imported: Int,
        val skipped: Int,
        val photosMissing: Int,
    ) : ImportResult()

    data class Failure(val reason: ImportError) : ImportResult()
}

/**
 * Importe un zip d'export. Idempotent par dédup `(arbreId, timestamp)` :
 * un import partiel (zip tronqué, IO error) laisse les captures déjà
 * ingérées et une seconde tentative reprend là où on s'est arrêté.
 *
 * Photo absente mais capture présente : on insère quand même (compteur
 * `photosMissing` remonté à l'UI), on ne perd pas l'historique pour une
 * photo manquante. Réimporter ensuite un zip complet répare les photos
 * absentes des captures déjà présentes, et complète leurs variantes.
 *
 * Les photos transitent par un dossier temporaire du même volume (l'ordre des
 * entrées du zip n'est pas garanti : `captures.json` peut arriver après) puis
 * sont renommées en place — jamais toutes en mémoire.
 */
class BackupImporter(
    private val context: Context,
    private val captureDao: CaptureDao,
    private val onImported: suspend () -> Unit = {},
) {
    suspend fun import(source: Uri): ImportResult = withContext(Dispatchers.IO) {
        val inStream = context.contentResolver.openInputStream(source)
            ?: return@withContext ImportResult.Failure(ImportError.IO_ERROR)
        val photosDir = File(context.getExternalFilesDir(null), "captures").apply { mkdirs() }
        // Un dossier par import : les restes d'un import tué avec le process
        // ne doivent pas se mêler au suivant.
        val cacheDir = context.externalCacheDir ?: context.cacheDir
        val stagingDir = File(cacheDir, "import-${UUID.randomUUID()}")
        importStream(inStream, photosDir, captureDao, stagingDir).also { resultat ->
            if (resultat is ImportResult.Success) onImported()
        }
    }
}

private class ZipAccumulator(val stagingDir: File, val maxTotalBytes: Long) {
    var meta: BackupMeta? = null
    var capturesJson: String? = null
    var totalBytes = 0L
    var entryCount = 0

    fun count(bytes: ByteArray) {
        totalBytes += bytes.size
        if (totalBytes > maxTotalBytes) {
            throw NoSpaceException("Backup dépasse les $maxTotalBytes octets disponibles")
        }
    }
}

private fun ZipInputStream.handleEntry(name: String, acc: ZipAccumulator) {
    when {
        name == META_JSON -> {
            val bytes = readBytesCapped(MAX_ENTRY_BYTES)
            acc.count(bytes)
            acc.meta = parseMeta(bytes)
        }
        name == CAPTURES_JSON -> {
            val bytes = readBytesCapped(MAX_ENTRY_BYTES)
            acc.count(bytes)
            acc.capturesJson = String(bytes)
        }
        name.startsWith(PHOTOS_DIR) -> handlePhotoEntry(name, acc)
    }
}

private fun ZipInputStream.handlePhotoEntry(name: String, acc: ZipAccumulator) {
    val basename = name.removePrefix(PHOTOS_DIR)
    if (basename.isEmpty() || basename.contains('/')) return
    val bytes = readBytesCapped(MAX_ENTRY_BYTES)
    acc.count(bytes)
    // Photo non-JPEG : skip silencieux ; comptée photosMissing si une
    // capture s'y réfère.
    if (hasJpegMagic(bytes)) File(acc.stagingDir, basename).writeBytes(bytes)
}

private fun extractZip(input: InputStream, acc: ZipAccumulator, checkActive: () -> Unit) {
    ZipInputStream(input.buffered()).use { zip ->
        while (true) {
            checkActive()
            val entry = zip.nextEntry ?: break
            acc.entryCount++
            if (acc.entryCount > MAX_ENTRY_COUNT) {
                throw BackupTooLargeException("Backup contient > $MAX_ENTRY_COUNT entrées")
            }
            val name = entry.name
            if (!entry.isDirectory && !isPathSuspicious(name)) {
                zip.handleEntry(name, acc)
            }
            zip.closeEntry()
        }
    }
}

internal suspend fun importStream(
    input: InputStream,
    photosDir: File,
    captureDao: CaptureDao,
    stagingDir: File,
    maxTotalBytes: Long = photosDir.usableSpace - FREE_SPACE_RESERVE_BYTES,
): ImportResult = withContext(Dispatchers.IO) {
    try {
        stagingDir.mkdirs()
        val parsed = ZipAccumulator(stagingDir, maxTotalBytes)
        val failure = tryExtract { extractZip(input, parsed) { ensureActive() } }
        if (failure != null) ImportResult.Failure(failure) else ingest(parsed, photosDir, captureDao)
    } finally {
        stagingDir.deleteRecursively()
    }
}

/** Exécute l'extraction et traduit l'exception en [ImportError] ; `null` = succès. */
private fun tryExtract(extract: () -> Unit): ImportError? =
    try {
        extract()
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: BackupTooLargeException) {
        Log.e(TAG, "Backup trop volumineux", e)
        ImportError.TOO_LARGE
    } catch (e: NoSpaceException) {
        Log.e(TAG, "Pas assez de place", e)
        ImportError.NO_SPACE
    } catch (e: ZipException) {
        Log.e(TAG, "Zip corrompu", e)
        ImportError.CORRUPT_ZIP
    } catch (e: IOException) {
        Log.e(TAG, "IO error en import", e)
        ImportError.IO_ERROR
    } catch (t: Throwable) {
        Log.e(TAG, "Échec lecture zip", t)
        ImportError.CORRUPT_ZIP
    }

private suspend fun ingest(
    parsed: ZipAccumulator,
    photosDir: File,
    captureDao: CaptureDao,
): ImportResult {
    if (parsed.entryCount == 0) {
        return ImportResult.Failure(ImportError.CORRUPT_ZIP)
    }
    val resolvedMeta = parsed.meta
        ?: return ImportResult.Failure(ImportError.META_MISSING)
    val resolvedCaptures = parsed.capturesJson
        ?: return ImportResult.Failure(ImportError.CAPTURES_MISSING)
    if (resolvedMeta.schemaVersion > CURRENT_SCHEMA_VERSION) {
        return ImportResult.Failure(ImportError.SCHEMA_TOO_NEW)
    }

    val captures = try {
        parseCaptures(resolvedCaptures)
    } catch (t: Throwable) {
        Log.e(TAG, "captures.json illisible", t)
        return ImportResult.Failure(ImportError.CAPTURES_MISSING)
    }

    var imported = 0
    var skipped = 0
    var photosMissing = 0

    for (capture in captures) {
        val photoReady = placePhoto(capture.photoFilename, parsed.stagingDir, photosDir)
        if (captureDao.captureExists(capture.arbreId, capture.timestamp)) {
            // Étiquettes posées depuis l'export : on les reprend, sans en retirer.
            val entity = capture.toEntity()
            if (entity.variants != 0) {
                captureDao.fusionnerVariantes(entity.arbreId, entity.timestamp, entity.variants)
            }
            skipped++
            continue
        }
        if (!photoReady) photosMissing++
        captureDao.insert(capture.toEntity())
        imported++
    }

    return ImportResult.Success(imported = imported, skipped = skipped, photosMissing = photosMissing)
}

/**
 * Met la photo extraite à sa place définitive. `true` si elle y est au retour ;
 * une photo déjà présente n'est jamais écrasée.
 */
private fun placePhoto(filename: String, stagingDir: File, photosDir: File): Boolean {
    // `filename` vient de captures.json, pas du nom d'entrée déjà filtré.
    if (filename.isEmpty() || filename.contains('/') || isPathSuspicious(filename)) return false
    val target = File(photosDir, filename)
    if (target.length() > 0L) return true
    val staged = File(stagingDir, filename)
    if (!staged.exists()) return false
    return staged.renameTo(target) || runCatching { staged.copyTo(target, overwrite = true) }
        .onFailure {
            Log.w(TAG, "Échec écriture photo $filename", it)
            target.delete()
        }
        .isSuccess
}

private fun parseMeta(bytes: ByteArray): BackupMeta {
    val o = JSONObject(String(bytes))
    return BackupMeta(
        appVersionCode = o.optInt("appVersionCode"),
        appVersionName = o.optString("appVersionName"),
        schemaVersion = o.getInt("schemaVersion"),
        captureCount = o.optInt("captureCount"),
        exportedAt = o.optLong("exportedAt"),
    )
}

private fun ZipInputStream.readBytesCapped(maxBytes: Long): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var total = 0L
    while (true) {
        val n = read(buf)
        if (n < 0) break
        total += n.toLong()
        if (total > maxBytes) {
            throw BackupTooLargeException("Entrée dépasse $maxBytes octets")
        }
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

// Path traversal : couvre les `\` Windows-style, les `..` de tous types et
// les paths absolus, en plus du filtre basename.
private fun isPathSuspicious(name: String): Boolean =
    name.contains('\\') || name.contains("..") || name.startsWith('/')

private fun hasJpegMagic(bytes: ByteArray): Boolean =
    bytes.size >= 3 &&
        bytes[0] == JPEG_MAGIC[0] &&
        bytes[1] == JPEG_MAGIC[1] &&
        bytes[2] == JPEG_MAGIC[2]

private fun parseCaptures(json: String): List<CaptureExport> {
    val arr = JSONArray(json)
    return buildList(arr.length()) {
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            add(
                CaptureExport(
                    arbreId = o.getLong("arbreId"),
                    speciesIndex = o.getInt("speciesIndex"),
                    remarquable = o.getBoolean("remarquable"),
                    timestamp = o.getLong("timestamp"),
                    latitudeDevice = o.getDouble("latitudeDevice"),
                    longitudeDevice = o.getDouble("longitudeDevice"),
                    photoFilename = o.getString("photoFilename"),
                    season = o.getInt("season"),
                    variants = o.optInt("variants", 0),
                )
            )
        }
    }
}
