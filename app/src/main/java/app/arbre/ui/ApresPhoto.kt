package app.arbre.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.arbre.ArbresApp
import app.arbre.data.BadgeDef
import app.arbre.data.QuestionVariante
import app.arbre.data.Variante
import app.arbre.data.rememberCaptureRepository
import app.arbre.data.rememberOnboardingStore
import app.arbre.data.rememberSpeciesIndex
import app.arbre.data.rememberVariantesRepository
import app.arbre.ui.common.ChoixSaisons
import app.arbre.ui.common.enToutesLettres
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

private val Variante.question: String
    get() = when (this) {
        Variante.FLEUR -> "Il était en fleur ?"
        Variante.FRUITS -> "Il portait des fruits ?"
        Variante.AUTOMNE -> "Il avait ses couleurs d'automne ?"
        Variante.NU -> "Il était tout nu, sans feuilles ?"
        Variante.BEBE, Variante.GEANT -> error("Taille reconnue, jamais demandée")
    }

/**
 * Ce qui suit une photo : annonce d'un bébé ou d'un géant, des badges gagnés, puis
 * la question sur la saison, quand une case manquante est plausible.
 *
 * Vit à côté du NavHost et pas dans `MapScreen` : la première photo d'une espèce
 * mène à sa fiche, et la carte filtrée photographie aussi. [voileLeve] faux =
 * célébration en cours, annonce et question attendent.
 *
 * L'annonce est un `Toast` et pas une snackbar : elle doit passer au-dessus de la
 * fiche de l'arbre, qui vit dans sa propre fenêtre.
 */
@Composable
internal fun ApresPhoto(voileLeve: Boolean) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as ArbresApp
    val captureRepo = rememberCaptureRepository()
    val variantesRepo = rememberVariantesRepository()
    val speciesIndex = rememberSpeciesIndex()
    val onboardingStore = rememberOnboardingStore()
    var taille by remember { mutableStateOf<Pair<Int, Variante>?>(null) }
    var badges by remember { mutableStateOf<List<BadgeDef>>(emptyList()) }
    var question by remember { mutableStateOf<QuestionVariante?>(null) }

    suspend fun annoncer(sk: Int, gagnees: Set<Variante>) {
        val nom = speciesIndex.get(sk)?.displayNomCommun.orEmpty()
        val texte = if (variantesRepo.etat().first().complete(sk)) {
            "$nom : carte complète !"
        } else {
            "$nom : ${gagnees.enToutesLettres()}, c'est noté !"
        }
        Toast.makeText(ctx, texte, Toast.LENGTH_LONG).show()
    }

    LaunchedEffect(Unit) {
        captureRepo.captureConfirmed.collect { event ->
            if (!onboardingStore.variantesPresentees.first()) return@collect
            val apres = variantesRepo.apresPhoto(event)
            taille = apres.taille?.let { event.speciesIndex to it }
            question = apres.question
        }
    }
    LaunchedEffect(Unit) {
        captureRepo.captureConfirmed.collect { event ->
            // Calculé avant de relire `badges`, que l'annonce a pu vider entre-temps.
            val gagnes = app.badgesGagnesPar(event)
            badges = badges + gagnes
        }
    }
    LaunchedEffect(taille, voileLeve) {
        val (sk, gagnee) = taille?.takeIf { voileLeve } ?: return@LaunchedEffect
        annoncer(sk, setOf(gagnee))
        taille = null
    }

    LaunchedEffect(badges, voileLeve) {
        if (!voileLeve || badges.isEmpty()) return@LaunchedEffect
        annoncerBadges(ctx, badges)
        badges = emptyList()
    }

    val posee = question?.takeIf { voileLeve } ?: return
    QuestionDialog(
        question = posee,
        nomEspece = speciesIndex.get(posee.speciesIndex)?.displayNomCommun.orEmpty(),
        onReponse = { saisons ->
            question = null
            if (saisons.isNotEmpty()) app.enregistrer {
                app.enAnnoncantLesBadges {
                    captureRepo.ajouterSaisons(posee.captureId, saisons)
                    withContext(Dispatchers.Main) { annoncer(posee.speciesIndex, saisons) }
                }
            }
        },
    )
}

/** Une seule saison possible : Oui ou Non. Plusieurs : on coche. */
@Composable
private fun QuestionDialog(
    question: QuestionVariante,
    nomEspece: String,
    onReponse: (Set<Variante>) -> Unit,
) {
    val seule = question.saisons.singleOrNull()
    var cochees by remember(question) { mutableStateOf(emptySet<Variante>()) }
    AlertDialog(
        onDismissRequest = { onReponse(emptySet()) },
        title = { Text(seule?.question ?: "Comment était-il ?") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                Text(
                    if (seule != null) {
                        "Cette variante manque à ta fiche « $nomEspece »."
                    } else {
                        "Ces variantes manquent à ta fiche « $nomEspece ». Coche ce qu'on voit sur ta photo."
                    },
                )
                if (seule == null) ChoixSaisons(question.saisons, cochees) { cochees = it }
            }
        },
        confirmButton = {
            if (seule != null) {
                TextButton(onClick = { onReponse(setOf(seule)) }) { Text("Oui") }
            } else {
                TextButton(onClick = { onReponse(cochees) }, enabled = cochees.isNotEmpty()) { Text("Valider") }
            }
        },
        dismissButton = {
            TextButton(onClick = { onReponse(emptySet()) }) {
                Text(if (seule != null) "Non" else "Rien de tout ça")
            }
        },
    )
}
