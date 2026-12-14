package com.bortho.sona.data

import com.bortho.sona.domain.Stem
import com.bortho.sona.domain.StemLayout

object Roles {
    fun available(band: BandEntity): List<SectionRole> = when (band.guitarMode) {
        GuitarMode.SINGLE -> listOf(SectionRole.MUTED, SectionRole.OTHER_SOLO)
        GuitarMode.DUAL -> listOf(SectionRole.MUTED, SectionRole.OTHER_SOLO, SectionRole.MY_SOLO, SectionRole.BOTH)
    }

    fun label(role: SectionRole, band: BandEntity): String = when (band.guitarMode) {
        GuitarMode.SINGLE -> if (role == SectionRole.MUTED || role == SectionRole.MY_SOLO) "Chitarra muta" else "Chitarra attiva"
        GuitarMode.DUAL -> when (role) {
            SectionRole.MUTED -> "Chitarre mute"
            SectionRole.OTHER_SOLO -> "Assolo di ${band.otherGuitarist.ifBlank { "altro chitarrista" }}"
            SectionRole.MY_SOLO -> "Mio assolo"
            SectionRole.BOTH -> "Entrambe attive"
        }
    }

    /**
     * Automation gain of each guitar stem for a role.
     * With a single guitar stem (one-guitar band, or two-guitar band separated on-device) the stem is audible when the
     * other guitarist solos (with the rhythm underneath, unavoidable) and muted otherwise.
     */
    fun stemGains(role: SectionRole, layout: StemLayout): Map<Stem, Float> = when (layout) {
        StemLayout.SINGLE_GUITAR -> mapOf(Stem.GUITAR to if (role == SectionRole.OTHER_SOLO || role == SectionRole.BOTH) 1f else 0f)
        StemLayout.LEAD_RHYTHM -> mapOf(
            Stem.LEAD to if (role == SectionRole.OTHER_SOLO || role == SectionRole.BOTH) 1f else 0f,
            Stem.RHYTHM to if (role == SectionRole.MY_SOLO || role == SectionRole.BOTH) 1f else 0f,
        )
    }
}

val masteryLabels = listOf("Da studiare", "Quasi", "Sicura")
