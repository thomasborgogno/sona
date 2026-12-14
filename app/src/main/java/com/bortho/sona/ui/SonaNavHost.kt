package com.bortho.sona.ui

import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.bortho.sona.player.PlayMode
import com.bortho.sona.ui.band.BandScreen
import com.bortho.sona.ui.bands.BandsScreen
import com.bortho.sona.ui.practice.PracticeScreen
import com.bortho.sona.ui.settings.SettingsScreen
import com.bortho.sona.ui.song.SongScreen
import com.bortho.sona.ui.tuner.TunerScreen
import kotlinx.serialization.Serializable

@Serializable object BandsRoute
@Serializable data class BandRoute(val bandId: Long)
@Serializable data class SongRoute(val songId: Long)
/** Show, focus or review session over a band's setlist. */
@Serializable data class PracticeRoute(val bandId: Long, val mode: String, val maxMastery: Int = 2, val fromSongId: Long = -1)
@Serializable object TunerRoute
@Serializable object SettingsRoute

@Composable
fun SonaNavHost() {
    val nav = rememberNavController()
    NavHost(navController = nav, startDestination = BandsRoute) {
        composable<BandsRoute> {
            BandsScreen(
                onOpenBand = { nav.navigate(BandRoute(it)) },
                onTuner = { nav.navigate(TunerRoute) },
                onSettings = { nav.navigate(SettingsRoute) },
            )
        }
        composable<BandRoute> {
            val r = it.toRoute<BandRoute>()
            BandScreen(
                bandId = r.bandId,
                onBack = { nav.popBackStack() },
                onOpenSong = { id -> nav.navigate(SongRoute(id)) },
                onPractice = { mode, maxMastery, from -> nav.navigate(PracticeRoute(r.bandId, mode.name, maxMastery, from ?: -1)) },
                onTuner = { nav.navigate(TunerRoute) },
            )
        }
        composable<SongRoute> {
            SongScreen(songId = it.toRoute<SongRoute>().songId, onBack = { nav.popBackStack() })
        }
        composable<PracticeRoute> {
            val r = it.toRoute<PracticeRoute>()
            PracticeScreen(r.bandId, PlayMode.valueOf(r.mode), r.maxMastery, r.fromSongId.takeIf { id -> id >= 0 }, onBack = { nav.popBackStack() })
        }
        composable<TunerRoute> { TunerScreen(onBack = { nav.popBackStack() }) }
        composable<SettingsRoute> { SettingsScreen(onBack = { nav.popBackStack() }) }
    }
}
