package com.bortho.sona.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.IntOffset
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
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

/** Tuner and settings are top-level utilities: they fade through instead of sliding along the X axis. */
private fun NavBackStackEntry.isTopLevel() = destination.hasRoute<TunerRoute>() || destination.hasRoute<SettingsRoute>()

/**
 * Screen transitions with the theme's expressive motion: Material shared axis X (a short slide plus fade) going
 * deeper into band → song/practice and back, fade through (fade + slight scale) for the top-level utilities.
 * The pop transitions are also used, seekably, by predictive back.
 */
private class NavMotion(private val spatial: FiniteAnimationSpec<IntOffset>, private val effects: FiniteAnimationSpec<Float>, private val fastEffects: FiniteAnimationSpec<Float>) {
    private val shift = { width: Int -> width / 10 }
    private fun AnimatedContentTransitionScope<NavBackStackEntry>.fadeThrough() = initialState.isTopLevel() || targetState.isTopLevel()

    val enter: AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = {
        if (fadeThrough()) fadeIn(effects) + scaleIn(effects, initialScale = 0.94f)
        else slideInHorizontally(spatial) { shift(it) } + fadeIn(effects)
    }
    val exit: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
        if (fadeThrough()) fadeOut(fastEffects)
        else slideOutHorizontally(spatial) { -shift(it) } + fadeOut(fastEffects)
    }
    val popEnter: AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = {
        if (fadeThrough()) fadeIn(effects) + scaleIn(effects, initialScale = 0.94f)
        else slideInHorizontally(spatial) { -shift(it) } + fadeIn(effects)
    }
    val popExit: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
        if (fadeThrough()) fadeOut(fastEffects)
        else slideOutHorizontally(spatial) { shift(it) } + fadeOut(fastEffects)
    }
}

@Composable
fun SonaNavHost() {
    val nav = rememberNavController()
    val scheme = MaterialTheme.motionScheme
    val motion = remember(scheme) { NavMotion(scheme.defaultSpatialSpec(), scheme.defaultEffectsSpec(), scheme.fastEffectsSpec()) }
    NavHost(
        navController = nav,
        startDestination = BandsRoute,
        enterTransition = motion.enter,
        exitTransition = motion.exit,
        popEnterTransition = motion.popEnter,
        popExitTransition = motion.popExit,
    ) {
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
