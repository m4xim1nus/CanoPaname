package app.arbre.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import app.arbre.data.CaptureRepository
import app.arbre.data.OnboardingStore
import app.arbre.data.SplashTip
import app.arbre.data.SplashTipsRepository
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Cadence de rotation des tips. 7 s ≈ 2 cycles de la couronne mini-platanes (3500 ms). */
private const val ROTATION_INTERVAL_MS = 7_000L

/** Attente maximale des stats joueur avant le 1er tip : la durée d'apparition du hero. */
private const val PLAYER_STATS_WAIT_MS = 600L

/** Placeholders runtime supportés. Doit rester aligné avec `tools/splash_tips.py`. */
private val SUPPORTED_PLACEHOLDERS = setOf(
    "speciesCount", "remarquableCount", "daysSinceFirst",
)

private val PLACEHOLDER_REGEX = Regex("""\{([a-zA-Z]+)\}""")

/**
 * Pilote l'affichage des tips informatifs du `ColdStartSplash` :
 *
 * - Au mount : décide du mode `intro` (séquence figée 10 tips d'accueil) vs
 *   `random` (shuffle non-répétitif sur tout le pool éligible) selon le flag
 *   persistant `splashIntroSeen` (DataStore Preferences `onboarding`).
 * - Snapshot **une seule fois** les Flows joueur (espèces vues, remarquables,
 *   première capture). Les valeurs servent à filtrer les tips `requires` et à
 *   substituer les placeholders `{speciesCount}`, `{remarquableCount}`,
 *   `{daysSinceFirst}`. Si Room est lent, le splash affiche d'autres tips au
 *   bout de [PLAYER_STATS_WAIT_MS].
 * - Rotation : tick de [ROTATION_INTERVAL_MS] ms. Le 1er tip reste affiché
 *   un tick entier.
 * - Persistance : pose `splashIntroSeen=true` dès l'affichage du 1er tip
 *   d'intro **dans une session post-onboarding** (`onboardingDone == true`).
 *   Le mount transient du fallback `MAP` du NavHost (round-trip DataStore
 *   initial pré-Welcome) ne consume pas l'intro. Un crash *avant* le mount
 *   post-Welcome garde l'intro pour la session suivante.
 */
@Composable
fun rememberSplashTipText(
    repository: SplashTipsRepository,
    captureRepository: CaptureRepository,
    onboardingStore: OnboardingStore,
): State<String?> {
    val state = remember { mutableStateOf<String?>(null) }
    val playerSnapshot = remember { mutableStateOf<Map<String, Int>?>(null) }
    // Mode figé une fois au mount via `.first()` — surtout PAS `collectAsState` :
    // `markSplashIntroSeen()` ferait re-emit le Flow → re-launch du
    // LaunchedEffect rotation → reset de la séquence en plein milieu.
    val isIntroMode = remember { mutableStateOf<Boolean?>(null) }

    LaunchedEffect(Unit) {
        // Suspend jusqu'à `onboardingDone == true`. Deux cas couverts :
        // - Mount transient de la carte par défaut du `ArbresNavHost` pré-Welcome :
        //   `onboardingDone` reste à `false` jusqu'à cancellation par démontage
        //   (le `LaunchedEffect` de redirection bascule vers le WelcomeScreen),
        //   l'intro n'est pas consommée.
        // - Mount post-Welcome : `WelcomeScreen.onContinue` lance `markDone()`
        //   en parallèle de `nav.navigate(MAP)` — un `.first()` nu attraperait
        //   souvent encore `false`. `.first { it }` attend l'edit DataStore.
        //   Le `startDestination` du NavHost étant une constante, ce mount-là est
        //   stable (pas de reconstruction de graphe à l'arrivée de `markDone()`).
        onboardingStore.onboardingDone.first { it }
        isIntroMode.value = !onboardingStore.splashIntroSeen.first()
    }

    // Snapshot unique des stats joueur. Pendant le splash, aucune capture
    // n'est possible (la map n'est pas prête), la photo est donc figée.
    LaunchedEffect(repository) {
        try {
            val (speciesCount, remarquableCount, firstTs) = combine(
                captureRepository.capturedSpeciesIndices(),
                captureRepository.capturedRemarquableIds(),
                captureRepository.firstCaptureTimestamp(),
            ) { s, r, f ->
                Triple(s.size, r.size, f)
            }.first()

            val daysSince = if (firstTs != null) {
                ((System.currentTimeMillis() - firstTs) / 86_400_000L)
                    .toInt()
                    .coerceAtLeast(0)
            } else 0

            playerSnapshot.value = mapOf(
                "speciesCount" to speciesCount,
                "remarquableCount" to remarquableCount,
                "daysSinceFirst" to daysSince,
            )
        } catch (_: Exception) {
            // Room indisponible : on continue avec un snapshot vide → seuls
            // les tips sans `requires` sont éligibles. Pas de crash splash.
            playerSnapshot.value = emptyMap()
        }
    }

    // Aucune clé qui change après le 1er tip : relancer l'effet en tirerait un
    // autre, et le premier ne se lirait pas. On en voit souvent un seul par lancement.
    LaunchedEffect(repository, isIntroMode.value) {
        val mode = isIntroMode.value ?: return@LaunchedEffect
        if (mode) {
            val intro = repository.intro.mapNotNull { repository.tipsById[it] }
            if (intro.isEmpty()) return@LaunchedEffect
            state.value = intro.first().text
            // Consomme l'intro dès le 1er tip posé : un splash court suffit à
            // faire basculer en mode random aux sessions suivantes. Le mode est
            // figé via `remember`, cette écriture ne re-fire pas le LaunchedEffect.
            onboardingStore.markSplashIntroSeen()
            var idx = 0
            while (true) {
                delay(ROTATION_INTERVAL_MS)
                idx = (idx + 1) % intro.size
                state.value = intro[idx].text
            }
        }

        // Le temps que le hero apparaisse, sinon les tips joueur ne sortiraient
        // jamais en premier. Room peut mettre des secondes à s'ouvrir : on n'attend pas plus.
        withTimeoutOrNull(PLAYER_STATS_WAIT_MS) {
            snapshotFlow { playerSnapshot.value }.first { it != null }
        }
        val shown = mutableSetOf<String>()
        while (true) {
            val player = playerSnapshot.value ?: emptyMap()
            val eligible = repository.tips.filter { isEligible(it, player) }
            val tip = (eligible.filter { it.id !in shown }.ifEmpty { shown.clear(); eligible })
                .randomOrNull() ?: return@LaunchedEffect
            shown += tip.id
            state.value = render(tip, player)
            delay(ROTATION_INTERVAL_MS)
        }
    }

    return state
}

/**
 * Tip affichable avec ces stats joueur : tous ses `requires` sont > 0, et tout
 * nombre inséré dans la phrase vaut au moins 2 — les gabarits sont écrits au
 * pluriel (« Tu as croisé {speciesCount} espèces »).
 */
internal fun isEligible(tip: SplashTip, player: Map<String, Int>): Boolean =
    tip.requires.all { req ->
        val min = if ("{$req}" in tip.text) 2 else 1
        (player[req] ?: 0) >= min
    }

/**
 * Substitue les placeholders `{xxx}`. Clé absente → `"0"` (défensif : une
 * phrase mal taggée n'explose pas le splash, elle affiche `"0"`).
 */
private fun render(tip: SplashTip, substitutions: Map<String, Int>): String {
    return PLACEHOLDER_REGEX.replace(tip.text) { match ->
        val key = match.groupValues[1]
        if (key !in SUPPORTED_PLACEHOLDERS) match.value else (substitutions[key] ?: 0).toString()
    }
}
