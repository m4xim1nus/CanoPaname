package app.arbre.ui.common

import java.text.NumberFormat
import java.util.Locale

/**
 * Libellés chiffrés des cartes « À Paris », partagés par les fiches espèce et
 * genre. Fonctions pures, testées JVM.
 */

private const val SMALLEST_SHOWN_SHARE = 0.001

private fun frNumber(): NumberFormat = NumberFormat.getInstance(Locale.FRENCH)

private fun frPercent(): NumberFormat = NumberFormat.getPercentInstance(Locale.FRENCH).apply {
    minimumFractionDigits = 1
    maximumFractionDigits = 1
}

internal fun formatCount(n: Int): String = frNumber().format(n)

/** « 0 arbre », « 1 arbre », « 1 234 arbres » : le pluriel commence à 2. */
internal fun formatTreeCount(n: Int): String = "${formatCount(n)} arbre${if (n > 1) "s" else ""}"

/**
 * Part du dataset, à une décimale. Sous 0,1 % on écrit « moins de 0,1 % » :
 * l'arrondi donnerait « 0,0 % » pour une espèce pourtant présente (l'asset
 * lui-même arrondit la part à 4 décimales, donc à 0.0 sous ~11 arbres).
 */
internal fun formatShare(share: Double): String =
    if (share < SMALLEST_SHOWN_SHARE) {
        "moins de ${frPercent().format(SMALLEST_SHOWN_SHARE)}"
    } else {
        frPercent().format(share)
    }

/** Sur-représentation d'un arrondissement : « ×2,4 ». */
internal fun formatRatio(ratio: Double): String =
    "×" + frNumber().apply {
        minimumFractionDigits = 1
        maximumFractionDigits = 1
    }.format(ratio)
