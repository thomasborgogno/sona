package com.bortho.sona.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** App-specific icons not in the Material set. */
object SonaIcons {
    /** A tuning fork (diapason), for the tuner: two prongs joined by a U, on a handle. 24×24, stroked. */
    val TuningFork: ImageVector by lazy {
        ImageVector.Builder(name = "TuningFork", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .path(
                stroke = SolidColor(Color.Black), strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            ) {
                // Prongs and the U that joins them.
                moveTo(8f, 2.5f)
                verticalLineTo(10.5f)
                arcTo(4f, 4f, 0f, isMoreThanHalf = false, isPositiveArc = false, 16f, 10.5f)
                verticalLineTo(2.5f)
                // Handle.
                moveTo(12f, 14.5f)
                verticalLineTo(21.5f)
            }
            .build()
    }
}
