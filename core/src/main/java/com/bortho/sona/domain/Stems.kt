package com.bortho.sona.domain

/** Audio tracks a song can have. File names under the song directory are `<fileName>.ogg`. */
enum class Stem(val fileName: String) {
    /** Everything except the separated guitar(s): mix minus guitars. */
    REST("rest"),
    /** Single guitar stem (one-guitar band, or two-guitar band separated without a lead/rhythm model). */
    GUITAR("guitar"),
    LEAD("lead"),
    RHYTHM("rhythm"),
    /** In-ear click; shares one offset with [COUNTER]. */
    CLICK("click"),
    /** In-ear counter/cues; shares one offset with [CLICK]. */
    COUNTER("counter"),
}

/** Which guitar stems a song has after separation. */
enum class StemLayout { SINGLE_GUITAR, LEAD_RHYTHM }
