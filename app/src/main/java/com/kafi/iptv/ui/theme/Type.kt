package com.kafi.iptv.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val default = Typography()

val KafiTypography = Typography(
    headlineMedium = default.headlineMedium.copy(
        fontWeight = FontWeight.Bold,
        fontFamily = FontFamily.SansSerif
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp
    ),
    titleMedium = default.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    bodyMedium = default.bodyMedium.copy(fontFamily = FontFamily.SansSerif),
    labelLarge = default.labelLarge.copy(fontWeight = FontWeight.SemiBold)
)
