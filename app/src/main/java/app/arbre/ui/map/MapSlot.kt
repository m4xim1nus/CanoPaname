package app.arbre.ui.map

import app.arbre.data.CaptureRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

/**
 * Une carte affichée par [MapScreen] : la persistante ([MapHost]) ou la
 * jetable du mode filtré ([FilteredMap]). Écrit par le pipeline de contenu,
 * lu par la composition.
 */
interface MapSlot {
    val mapView: MapView

    /** Posée par le callback `getMapAsync`. */
    var map: MapLibreMap?

    /** Posé une fois `addArbresLayers` passé : les layers d'arbres existent. */
    var style: Style?

    /** Pilote le splash : vrai une fois les arbres réellement rendus. */
    var pinsRendered: Boolean

    /** Carte sur fond uni (cf. [loadStyleOrFallback]) et utilisateur pas encore prévenu. */
    var baseMapMissing: Boolean
}

/** Ce que le joueur a débloqué : espèces (sks) et arbres remarquables (ids). */
internal data class Captured(val species: Set<Int>, val remarquables: Set<Long>)

internal fun CaptureRepository.captured(): Flow<Captured> =
    combine(capturedSpeciesIndices(), capturedRemarquableIds(), ::Captured)
