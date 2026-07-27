package app.arbre.hunt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HuntMilestonesTest {

    private fun target(
        distanceM: Float,
        id: Long = 1L,
        bearing: Float = 90f,
        course: Float? = null,
        speed: Float? = null,
        previousCaptured: Boolean = false,
    ) = MilestoneReading.Target(id, distanceM, bearing, course, speed, previousCaptured)

    // ---------- lancement ----------

    @Test
    fun lancement_sans_fix_annonce_attente_gps_une_seule_fois() {
        val s1 = stepMilestones(MilestoneState(), null, 0L)
        assertEquals(Announcement.Launch(null, null), s1.announcement)
        assertTrue(s1.state.launched)
        val s2 = stepMilestones(s1.state, null, 500L)
        assertNull(s2.announcement)
    }

    @Test
    fun lancement_avec_fix_annonce_cible_distance_et_zone() {
        val step = stepMilestones(MilestoneState(), target(850f), 0L)
        val a = step.announcement as Announcement.Launch
        assertEquals(850f, a.distanceM!!, 0f)
        assertEquals(Direction.Cardinal(CardinalPoint.EST), a.direction)
        assertEquals(1L, step.state.announcedTargetId!!.toLong())
        assertEquals(MilestoneZone.KM1, step.state.zone)
    }

    @Test
    fun lancement_sous_un_kilometre_sans_palier_doublonne() {
        val s1 = stepMilestones(MilestoneState(), target(400f), 0L)
        assertTrue(s1.announcement is Announcement.Launch)
        assertEquals(MilestoneZone.M500, s1.state.zone)
        // Tick suivant à peine plus proche : même zone, rien à dire.
        val s2 = stepMilestones(s1.state, target(390f), 500L)
        assertNull(s2.announcement)
    }

    @Test
    fun lancement_sur_la_cible_ne_double_pas_tu_y_es() {
        val s1 = stepMilestones(MilestoneState(), target(15f), 0L)
        assertTrue(s1.announcement is Announcement.Launch)
        assertEquals(MilestoneZone.ARRIVED, s1.state.zone)
        val s2 = stepMilestones(s1.state, target(12f), 20_000L)
        assertNull(s2.announcement)
    }

    // ---------- paliers ----------

    @Test
    fun palier_franchi_annonce_avec_distance_reelle() {
        val s1 = stepMilestones(MilestoneState(), target(1_100f), 0L)
        val s2 = stepMilestones(s1.state, target(950f), 60_000L)
        assertEquals(Announcement.Milestone(950f, Direction.Cardinal(CardinalPoint.EST)), s2.announcement)
        assertEquals(MilestoneZone.KM1, s2.state.zone)
    }

    @Test
    fun oscillation_autour_d_un_seuil_n_annonce_qu_une_fois() {
        val s1 = stepMilestones(MilestoneState(), target(150f), 0L)
        val s2 = stepMilestones(s1.state, target(95f), 60_000L)
        assertTrue(s2.announcement is Announcement.Milestone)
        // Remonte à 110 m (< sortie 130) : pas de ré-armement…
        val s3 = stepMilestones(s2.state, target(110f), 120_000L)
        assertNull(s3.announcement)
        assertEquals(MilestoneZone.M100, s3.state.zone)
        // …donc re-descendre à 95 m ne re-déclenche pas.
        val s4 = stepMilestones(s3.state, target(95f), 180_000L)
        assertNull(s4.announcement)
    }

    @Test
    fun re_eloignement_au_dela_de_la_marge_rearme_le_palier() {
        val s1 = stepMilestones(MilestoneState(), target(150f), 0L)
        val s2 = stepMilestones(s1.state, target(95f), 60_000L)
        assertTrue(s2.announcement is Announcement.Milestone)
        // Sortie à 140 m (> 130) : ré-armement silencieux.
        val s3 = stepMilestones(s2.state, target(140f), 120_000L)
        assertNull(s3.announcement)
        assertEquals(MilestoneZone.M250, s3.state.zone)
        val s4 = stepMilestones(s3.state, target(95f), 180_000L)
        assertTrue(s4.announcement is Announcement.Milestone)
    }

    @Test
    fun saut_gps_multi_paliers_annonce_seulement_la_zone_courante() {
        val s1 = stepMilestones(MilestoneState(), target(1_100f), 0L)
        val s2 = stepMilestones(s1.state, target(180f), 60_000L)
        assertEquals(Announcement.Milestone(180f, Direction.Cardinal(CardinalPoint.EST)), s2.announcement)
        assertEquals(MilestoneZone.M250, s2.state.zone)
    }

    @Test
    fun remontee_en_cascade_traverse_plusieurs_zones() {
        val s1 = stepMilestones(MilestoneState(), target(95f), 0L)
        assertEquals(MilestoneZone.M100, s1.state.zone)
        // 95 → 310 m : sort de M100 (130) et de M250 (300), silencieusement.
        val s2 = stepMilestones(s1.state, target(310f), 60_000L)
        assertNull(s2.announcement)
        assertEquals(MilestoneZone.M500, s2.state.zone)
    }

    // ---------- throttle ----------

    @Test
    fun palier_throttle_est_retente_pas_perdu() {
        val s1 = stepMilestones(MilestoneState(), target(1_100f), 0L)
        // Palier franchi 5 s après le Launch : throttlé, état intact.
        val s2 = stepMilestones(s1.state, target(950f), 5_000L)
        assertNull(s2.announcement)
        assertEquals(MilestoneZone.FAR, s2.state.zone)
        // Retenté après la fenêtre : l'annonce part.
        val s3 = stepMilestones(s2.state, target(940f), 13_000L)
        assertTrue(s3.announcement is Announcement.Milestone)
    }

    @Test
    fun arrivee_court_circuite_le_throttle_global() {
        val s1 = stepMilestones(MilestoneState(), target(100f), 0L)
        val s2 = stepMilestones(s1.state, target(18f), 4_000L)
        assertEquals(Announcement.Arrived, s2.announcement)
        assertEquals(MilestoneZone.ARRIVED, s2.state.zone)
    }

    @Test
    fun arrivee_ne_se_repete_pas_sous_le_seuil_de_sortie() {
        val s1 = stepMilestones(MilestoneState(), target(100f), 0L)
        val s2 = stepMilestones(s1.state, target(40f), 60_000L)
        assertEquals(Announcement.Arrived, s2.announcement)
        // 40 → 70 m (< sortie 80) → 40 m : silence.
        val s3 = stepMilestones(s2.state, target(70f), 120_000L)
        assertNull(s3.announcement)
        val s4 = stepMilestones(s3.state, target(40f), 175_000L)
        assertNull(s4.announcement)
    }

    // ---------- rappel périodique ----------

    @Test
    fun rappel_apres_silence_prolonge_sans_palier() {
        // Boucle de course à 600-900 m : aucun seuil franchi, mais pas plus
        // de 3 min de silence.
        val s1 = stepMilestones(MilestoneState(), target(800f), 0L)
        val s2 = stepMilestones(s1.state, target(750f), 100_000L)
        assertNull(s2.announcement)
        val s3 = stepMilestones(s2.state, target(820f), 185_000L)
        assertEquals(Announcement.Milestone(820f, Direction.Cardinal(CardinalPoint.EST)), s3.announcement)
        // Le rappel réarme le chrono.
        val s4 = stepMilestones(s3.state, target(810f), 200_000L)
        assertNull(s4.announcement)
    }

    @Test
    fun rappel_lors_d_un_rearmement_silencieux() {
        val s1 = stepMilestones(MilestoneState(), target(95f), 0L)
        assertEquals(MilestoneZone.M100, s1.state.zone)
        // Ré-éloignement (95 → 140 m) ET silence > 3 min : la remontée de
        // zone reste silencieuse en soi, mais le rappel profite du tick.
        val s2 = stepMilestones(s1.state, target(140f), 200_000L)
        assertTrue(s2.announcement is Announcement.Milestone)
        assertEquals(MilestoneZone.M250, s2.state.zone)
    }

    @Test
    fun pas_de_rappel_en_zone_d_arrivee() {
        // Stationné sur l'arbre (rituel photo) : la voix se tait.
        val s1 = stepMilestones(MilestoneState(), target(15f), 0L)
        assertEquals(MilestoneZone.ARRIVED, s1.state.zone)
        val s2 = stepMilestones(s1.state, target(14f), 400_000L)
        assertNull(s2.announcement)
    }

    // ---------- changement de cible ----------

    @Test
    fun premiere_acquisition_apres_lancement_sans_fix() {
        val s1 = stepMilestones(MilestoneState(), null, 0L)
        // Fix arrivé 4 s après : dérogation courte, pas 12 s d'attente.
        val s2 = stepMilestones(s1.state, target(300f), 4_000L)
        val a = s2.announcement as Announcement.TargetAcquired
        assertEquals(false, a.isSwitch)
        assertEquals(MilestoneZone.M500, s2.state.zone)
    }

    @Test
    fun changement_de_cible_annonce_et_reinitialise_les_paliers() {
        val s1 = stepMilestones(MilestoneState(), target(95f, id = 1L), 0L)
        val s2 = stepMilestones(s1.state, target(800f, id = 2L), 60_000L)
        val a = s2.announcement as Announcement.TargetAcquired
        assertEquals(true, a.isSwitch)
        assertEquals(2L, s2.state.announcedTargetId!!.toLong())
        assertEquals(MilestoneZone.KM1, s2.state.zone)
    }

    @Test
    fun hysterese_d_identite_exige_nettement_plus_proche() {
        // Le critère pur derrière computeStickyReadout (la partie Android de
        // la collance n'est pas testable JVM). Quasi équidistants : la cible
        // en place garde la main.
        assertEquals(false, clearlyCloser(300f, incumbentDistanceM = 305f))
        // Marge relative : 15 % de 500 = 75 m.
        assertEquals(false, clearlyCloser(430f, incumbentDistanceM = 500f))
        assertEquals(true, clearlyCloser(300f, incumbentDistanceM = 500f))
        // Marge plancher 40 m à courte distance.
        assertEquals(false, clearlyCloser(65f, incumbentDistanceM = 100f))
        assertEquals(true, clearlyCloser(55f, incumbentDistanceM = 100f))
        // Cible en place sortie de lice (capturée) : bascule directe.
        assertEquals(true, clearlyCloser(800f, incumbentDistanceM = null))
        // Distance candidate aberrante : on ne bascule pas.
        assertEquals(false, clearlyCloser(Float.NaN, incumbentDistanceM = 100f))
    }

    @Test
    fun tous_decouverts_se_rearme_si_une_cible_revient_en_lice() {
        val s1 = stepMilestones(MilestoneState(), MilestoneReading.AllDiscovered(), 0L)
        assertEquals(Announcement.AllDiscovered(), s1.announcement)
        // Capture supprimée : une cible revient…
        val s2 = stepMilestones(s1.state, target(300f), 60_000L)
        assertTrue(s2.announcement is Announcement.TargetAcquired)
        // …puis re-capturée : l'annonce doit rejouer.
        val s3 = stepMilestones(s2.state, MilestoneReading.AllDiscovered(), 120_000L)
        assertEquals(Announcement.AllDiscovered(), s3.announcement)
    }

    @Test
    fun distance_aberrante_tombe_en_far_sans_lever() {
        assertEquals(MilestoneZone.FAR, zoneOf(Float.NaN))
        assertEquals(MilestoneZone.FAR, zoneOf(Float.POSITIVE_INFINITY))
    }

    @Test
    fun changement_de_cible_throttle_ne_change_pas_l_etat() {
        val s1 = stepMilestones(MilestoneState(), target(95f, id = 1L), 0L)
        val s2 = stepMilestones(s1.state, target(800f, id = 2L), 5_000L)
        assertNull(s2.announcement)
        assertEquals(1L, s2.state.announcedTargetId!!.toLong())
        assertEquals(MilestoneZone.M100, s2.state.zone)
    }

    // ---------- tous découverts ----------

    @Test
    fun tous_decouverts_annonce_une_fois() {
        val s1 = stepMilestones(MilestoneState(), MilestoneReading.AllDiscovered(), 0L)
        assertEquals(Announcement.AllDiscovered(), s1.announcement)
        assertTrue(s1.state.launched)
        val s2 = stepMilestones(s1.state, MilestoneReading.AllDiscovered(), 500L)
        assertNull(s2.announcement)
    }

    // ---------- relance post-capture ----------

    @Test
    fun capture_de_la_cible_relance_vers_la_suivante_avec_bien_joue() {
        // Arrivé sur la cible 1 (zone ARRIVED), capture, la cible 2 prend la
        // main au tick Room suivant.
        val s1 = stepMilestones(MilestoneState(), target(40f, id = 1L), 0L)
        assertEquals(MilestoneZone.ARRIVED, s1.state.zone)
        val s2 = stepMilestones(s1.state, target(480f, id = 2L, previousCaptured = true), 60_000L)
        val a = s2.announcement as Announcement.TargetAcquired
        assertEquals(true, a.isSwitch)
        assertEquals(true, a.afterCapture)
        assertEquals(2L, s2.state.announcedTargetId!!.toLong())
        // La zone est reposée pour la nouvelle cible : pas d'ARRIVED résiduel.
        assertEquals(MilestoneZone.M500, s2.state.zone)
    }

    @Test
    fun relance_post_capture_deroge_au_throttle_global() {
        val s1 = stepMilestones(MilestoneState(), target(40f, id = 1L), 0L)
        // 5 s après la dernière annonce (< 12 s, ≥ 3 s) : l'annonce part.
        val s2 = stepMilestones(s1.state, target(480f, id = 2L, previousCaptured = true), 5_000L)
        val a = s2.announcement as Announcement.TargetAcquired
        assertEquals(true, a.afterCapture)
    }

    @Test
    fun relance_post_capture_throttlee_sous_trois_secondes_est_retentee() {
        val s1 = stepMilestones(MilestoneState(), target(40f, id = 1L), 0L)
        val s2 = stepMilestones(s1.state, target(480f, id = 2L, previousCaptured = true), 2_000L)
        assertNull(s2.announcement)
        assertEquals(1L, s2.state.announcedTargetId!!.toLong())
        // Tick suivant, fenêtre courte passée : l'annonce part.
        val s3 = stepMilestones(s2.state, target(475f, id = 2L, previousCaptured = true), 4_000L)
        val a = s3.announcement as Announcement.TargetAcquired
        assertEquals(true, a.afterCapture)
    }

    @Test
    fun switch_naturel_reste_nouvelle_cible_sans_bien_joue() {
        val s1 = stepMilestones(MilestoneState(), target(95f, id = 1L), 0L)
        val s2 = stepMilestones(s1.state, target(800f, id = 2L), 60_000L)
        val a = s2.announcement as Announcement.TargetAcquired
        assertEquals(true, a.isSwitch)
        assertEquals(false, a.afterCapture)
    }

    @Test
    fun tous_decouverts_purge_la_cible_annoncee() {
        // Sans la purge, une cible revenue en lice après suppression d'une
        // capture serait acquittée d'un faux « Bien joué » (le service calcule
        // previousTargetCaptured sur announcedTargetId, qui pointerait encore
        // un arbre capturé).
        val s1 = stepMilestones(MilestoneState(), target(40f, id = 1L), 0L)
        val s2 = stepMilestones(s1.state, MilestoneReading.AllDiscovered(afterCapture = true), 10_000L)
        assertNull(s2.state.announcedTargetId)
        assertNull(s2.state.zone)
        // Capture supprimée : ré-acquisition en phrase nue, ni switch ni
        // « Bien joué » — même avec une lecture polluée (previousCaptured
        // vrai), l'id purgé rend le flag inopérant.
        val s3 = stepMilestones(s2.state, target(300f, id = 2L, previousCaptured = true), 60_000L)
        val a = s3.announcement as Announcement.TargetAcquired
        assertEquals(false, a.isSwitch)
        assertEquals(false, a.afterCapture)
    }

    @Test
    fun capture_du_dernier_remarquable_fusionne_bien_joue_et_bravo() {
        val s1 = stepMilestones(MilestoneState(), target(40f, id = 1L), 0L)
        val s2 = stepMilestones(s1.state, MilestoneReading.AllDiscovered(afterCapture = true), 10_000L)
        assertEquals(Announcement.AllDiscovered(afterCapture = true), s2.announcement)
        // One-shot : silence au tick suivant.
        val s3 = stepMilestones(s2.state, MilestoneReading.AllDiscovered(afterCapture = true), 11_000L)
        assertNull(s3.announcement)
    }

    // ---------- zones ----------

    @Test
    fun zone_brute_par_distance() {
        assertEquals(MilestoneZone.ARRIVED, zoneOf(15f))
        assertEquals(MilestoneZone.ARRIVED, zoneOf(45f))
        assertEquals(MilestoneZone.M100, zoneOf(60f))
        assertEquals(MilestoneZone.M250, zoneOf(200f))
        assertEquals(MilestoneZone.M500, zoneOf(400f))
        assertEquals(MilestoneZone.KM1, zoneOf(990f))
        assertEquals(MilestoneZone.FAR, zoneOf(1_500f))
    }

    // ---------- direction ----------

    @Test
    fun direction_relative_si_cap_et_vitesse_suffisante() {
        assertEquals(
            Direction.Relative(RelativeSector.DEVANT),
            directionFor(90f, courseDeg = 90f, speedMps = 3f, distanceM = 500f),
        )
        assertEquals(
            Direction.Relative(RelativeSector.DROITE),
            directionFor(180f, courseDeg = 90f, speedMps = 3f, distanceM = 500f),
        )
        assertEquals(
            Direction.Relative(RelativeSector.GAUCHE),
            directionFor(0f, courseDeg = 90f, speedMps = 3f, distanceM = 500f),
        )
        assertEquals(
            Direction.Relative(RelativeSector.DERRIERE),
            directionFor(270f, courseDeg = 90f, speedMps = 3f, distanceM = 500f),
        )
    }

    @Test
    fun direction_cardinale_sans_cap_ou_trop_lent() {
        assertEquals(
            Direction.Cardinal(CardinalPoint.NORD_EST),
            directionFor(45f, courseDeg = null, speedMps = null, distanceM = 500f),
        )
        assertEquals(
            Direction.Cardinal(CardinalPoint.SUD),
            directionFor(180f, courseDeg = 90f, speedMps = 0.5f, distanceM = 500f),
        )
    }

    @Test
    fun pas_de_direction_sous_vingt_cinq_metres() {
        assertNull(directionFor(90f, courseDeg = 90f, speedMps = 3f, distanceM = 20f))
    }

    @Test
    fun bornes_de_secteurs_et_wrap() {
        // 0 = ±22,5° autour du nord.
        assertEquals(Direction.Cardinal(CardinalPoint.NORD), directionFor(350f, null, null, 500f))
        assertEquals(Direction.Cardinal(CardinalPoint.NORD), directionFor(10f, null, null, 500f))
        assertEquals(Direction.Cardinal(CardinalPoint.NORD_EST), directionFor(23f, null, null, 500f))
        assertEquals(Direction.Cardinal(CardinalPoint.NORD_OUEST), directionFor(337f, null, null, 500f))
        // Relatif : cible à 10° pour un cap à 350° = 20° relatif = devant.
        assertEquals(
            Direction.Relative(RelativeSector.DEVANT),
            directionFor(10f, courseDeg = 350f, speedMps = 3f, distanceM = 500f),
        )
    }

    // ---------- formulation ----------

    @Test
    fun formatage_distances_parlees() {
        assertEquals("distance inconnue", formatDistanceSpoken(Float.NaN))
        assertEquals("60 mètres", formatDistanceSpoken(62f))
        assertEquals("10 mètres", formatDistanceSpoken(3f))
        assertEquals("850 mètres", formatDistanceSpoken(848f))
        assertEquals("un kilomètre", formatDistanceSpoken(1_020f))
        assertEquals("1,4 kilomètre", formatDistanceSpoken(1_390f))
        assertEquals("2 kilomètres", formatDistanceSpoken(1_980f))
        assertEquals("2,5 kilomètres", formatDistanceSpoken(2_530f))
        // L'arrondi 50 m qui atteint 1000 bascule en kilomètres.
        assertEquals("un kilomètre", formatDistanceSpoken(990f))
    }

    @Test
    fun formatage_des_phrases() {
        assertEquals(
            "Chasse lancée. En attente du signal GPS.",
            formatAnnouncement(Announcement.Launch(null, null)),
        )
        assertEquals(
            "Chasse lancée. Arbre remarquable à 850 mètres, au nord-est.",
            formatAnnouncement(Announcement.Launch(850f, Direction.Cardinal(CardinalPoint.NORD_EST))),
        )
        assertEquals(
            "Arbre remarquable à 300 mètres, sur ta gauche.",
            formatAnnouncement(
                Announcement.TargetAcquired(300f, Direction.Relative(RelativeSector.GAUCHE), isSwitch = false),
            ),
        )
        assertEquals(
            "Nouvelle cible. Arbre remarquable à 300 mètres, devant toi.",
            formatAnnouncement(
                Announcement.TargetAcquired(300f, Direction.Relative(RelativeSector.DEVANT), isSwitch = true),
            ),
        )
        assertEquals(
            "Arbre remarquable à 500 mètres.",
            formatAnnouncement(Announcement.Milestone(500f, null)),
        )
        assertEquals(
            "Tu y es ! L'arbre remarquable est tout proche.",
            formatAnnouncement(Announcement.Arrived),
        )
        assertEquals(
            "Tous les arbres remarquables sont découverts. Bravo !",
            formatAnnouncement(Announcement.AllDiscovered()),
        )
        assertEquals(
            "Bien joué, arbre capturé ! Nouvelle cible : Arbre remarquable à 300 mètres, devant toi.",
            formatAnnouncement(
                Announcement.TargetAcquired(
                    300f,
                    Direction.Relative(RelativeSector.DEVANT),
                    isSwitch = true,
                    afterCapture = true,
                ),
            ),
        )
        assertEquals(
            "Bien joué, arbre capturé ! Tous les arbres remarquables sont découverts. Bravo !",
            formatAnnouncement(Announcement.AllDiscovered(afterCapture = true)),
        )
    }
}
