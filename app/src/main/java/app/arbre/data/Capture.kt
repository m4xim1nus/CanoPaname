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
    fun toCapture(): Capture = Capture(
        id = id,
        arbreId = arbreId,
        speciesIndex = speciesIndex,
        remarquable = remarquable,
        timestamp = timestamp,
        latitudeDevice = latitudeDevice,
        longitudeDevice = longitudeDevice,
        photoPath = photoPath,
        season = Season.fromStored(season),
        variants = variants,
    )
}

data class Capture(
    val id: Long,
    val arbreId: Long,
    val speciesIndex: Int,
    val remarquable: Boolean,
    val timestamp: Long,
    val latitudeDevice: Double,
    val longitudeDevice: Double,
    val photoPath: String,
    val season: Season,
    val variants: Int = 0,
) {
    val variantes: Set<Variante> get() = variants.versVariantes()
}

// Depuis v3, `photoPath` est un basename (UUID.jpg). Les fichiers vivent
// tous sous `<externalFilesDir>/captures/`.
fun Capture.resolvedFile(context: Context): File =
    File(File(context.getExternalFilesDir(null), "captures"), photoPath)

fun CaptureEntity.resolvedFile(context: Context): File =
    File(File(context.getExternalFilesDir(null), "captures"), photoPath)

