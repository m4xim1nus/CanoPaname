package app.arbre.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.io.File

@Entity(
    tableName = "capture",
    indices = [
        Index("arbreId"),
        Index("speciesIndex"),
    ],
)
data class CaptureEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val arbreId: Long,
    val speciesIndex: Int,
    val remarquable: Boolean,
    val timestamp: Long,
    val latitudeDevice: Double,
    val longitudeDevice: Double,
    val photoPath: String,
    val season: Int,
    /** Masque de [Variante.bit] : ce que cette photo montre. Une taille inscrite ne change plus. */
    @ColumnInfo(defaultValue = "0") val variants: Int = 0,
) {
    /** [especeRetenue] : [SpeciesIndex.retenue]. */
    fun toCapture(especeRetenue: (Int) -> Int): Capture = Capture(
        id = id,
        arbreId = arbreId,
        speciesIndex = especeRetenue(speciesIndex),
        remarquable = remarquable,
        timestamp = timestamp,
        latitudeDevice = latitudeDevice,
        longitudeDevice = longitudeDevice,
        photoPath = photoPath,
        season = Season.fromStored(season),
        variants = variants,
        speciesIndexEnregistre = speciesIndex,
    )
}

data class Capture(
    val id: Long,
    val arbreId: Long,
    /** L'espèce retenue si celle de la photo a été fusionnée depuis. */
    val speciesIndex: Int,
    val remarquable: Boolean,
    val timestamp: Long,
    val latitudeDevice: Double,
    val longitudeDevice: Double,
    val photoPath: String,
    val season: Season,
    val variants: Int = 0,
    /** Tel qu'en base, avant fusion : seuls les badges s'en servent (cf. [Classement.espece]). */
    val speciesIndexEnregistre: Int = speciesIndex,
) {
    val variantes: Set<Variante> get() = variants.versVariantes()
}

// Depuis v3, `photoPath` est un basename (UUID.jpg). Les fichiers vivent
// tous sous `<externalFilesDir>/captures/`.
fun Capture.resolvedFile(context: Context): File =
    File(File(context.getExternalFilesDir(null), "captures"), photoPath)

fun CaptureEntity.resolvedFile(context: Context): File =
    File(File(context.getExternalFilesDir(null), "captures"), photoPath)

