package app.arbre.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.arbre.ArbresApp
import app.arbre.R
import app.arbre.data.EtatVariantes
import app.arbre.data.Variante
import app.arbre.data.moisCourant
import app.arbre.data.rememberOnboardingStore
import app.arbre.ui.common.icone
import app.arbre.ui.theme.arbresColors

private const val LABEL_TOUTES = "Variantes à prendre"

/**
 * Bouton du mode « variantes à prendre », au-dessus de celui de la chasse. Absent
 * tant qu'il n'y a rien à montrer : c'est lui qui incite un joueur entouré
 * d'espèces déjà capturées, sans rien changer à la carte des autres.
 */
@Composable
internal fun BoxScope.VariantesFab(host: MapHost, etat: EtatVariantes?) {
    if (host.quickFilter != null || host.appliedQuickFilter != null) return
    if (etat == null || etat.aPrendre(moisCourant()).rien) return
    BoutonCarte(
        onClick = { host.chercherVariantes(FiltreVariantes(null, LABEL_TOUTES)) },
        modifier = Modifier
            .align(Alignment.BottomStart)
            .windowInsetsPadding(WindowInsets.navigationBars)
            // Un cran au-dessus du HuntFab : 56 dp de bouton et 12 dp d'écart.
            .padding(start = 16.dp, bottom = 84.dp),
    ) {
        Icon(
            painterResource(R.drawable.ic_variante_fleur),
            contentDescription = LABEL_TOUTES,
            tint = MaterialTheme.arbresColors.feuilleSombre,
        )
    }
}

/**
 * Présentation des variantes, une seule fois, au premier retour sur la carte après
 * la 10e espèce. [libre] = rien d'autre n'occupe l'écran.
 */
@Composable
internal fun VariantesPresentation(app: ArbresApp, libre: Boolean) {
    val store = rememberOnboardingStore()
    // `true` tant que le DataStore n'a pas répondu : jamais de message en double.
    val presentees by store.variantesPresentees.collectAsState(initial = true)
    // Fermable même si l'écriture échoue (disque plein) : la fenêtre bloque la carte.
    var fermee by rememberSaveable { mutableStateOf(false) }
    if (presentees || fermee || !libre) return
    val etat by remember(app) { app.variantesRepository.etat() }.collectAsState(initial = null)
    val nbEspeces = etat?.takeIf { it.actives }?.nbEspeces ?: return
    fun vu() {
        fermee = true
        app.enregistrer { store.markVariantesPresentees() }
    }
    AlertDialog(
        onDismissRequest = ::vu,
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text("Un arbre, plusieurs visages") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                Text(
                    "Déjà $nbEspeces espèces ! Chacune a maintenant des variantes à collectionner : " +
                        "en fleur, en fruits, aux couleurs d'automne, tout nu, bébé ou géant.",
                )
                LigneIconee(Variante.FLEUR.icone, "Sur la carte, ce bouton montre les arbres qui t'en donneraient une.")
                Text("Tes anciennes photos comptent aussi : ouvre-les pour dire ce qu'on y voit.")
            }
        },
        confirmButton = { TextButton(onClick = ::vu) { Text("Compris") } },
    )
}

@Composable
private fun LigneIconee(icone: Int, texte: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            painterResource(icone),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(28.dp),
        )
        Text(texte, modifier = Modifier.weight(1f))
    }
}
