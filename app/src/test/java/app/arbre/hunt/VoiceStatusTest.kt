package app.arbre.hunt

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceStatusTest {

    @Test
    fun moteur_sans_francais_degrade_en_bip() {
        // LANG_MISSING_DATA = -1, LANG_NOT_SUPPORTED = -2
        assertEquals(VoiceStatus.NoFrench, statusFromLanguageResult(-1))
        assertEquals(VoiceStatus.NoFrench, statusFromLanguageResult(-2))
        assertEquals(AnnounceAction.Beep, announceAction(VoiceStatus.NoFrench))
    }

    @Test
    fun francais_disponible_pret() {
        // LANG_AVAILABLE = 0, LANG_COUNTRY_AVAILABLE = 1, LANG_COUNTRY_VAR_AVAILABLE = 2
        assertEquals(VoiceStatus.Ready, statusFromLanguageResult(0))
        assertEquals(VoiceStatus.Ready, statusFromLanguageResult(1))
        assertEquals(VoiceStatus.Ready, statusFromLanguageResult(2))
    }

    @Test
    fun action_par_etat() {
        assertEquals(AnnounceAction.Queue, announceAction(VoiceStatus.Initializing))
        assertEquals(AnnounceAction.Speak, announceAction(VoiceStatus.Ready))
        assertEquals(AnnounceAction.Beep, announceAction(VoiceStatus.NoEngine))
        assertEquals(AnnounceAction.Beep, announceAction(VoiceStatus.NoFrench))
    }
}
