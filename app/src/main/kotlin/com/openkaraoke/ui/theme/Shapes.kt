package com.openkaraoke.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * Shape scale.
 *
 * Two radii, not six. Big rounded cards everywhere is the single most recognisable
 * "generated UI" tell, so this app uses a tight 8 dp for controls and a 14 dp for panels,
 * and leaves everything that is a bar or a chip to the shape that fits it (pill, or none).
 * Consistency beats variety: the same element has the same corner every time.
 */
val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)
