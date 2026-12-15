package com.trendit.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

private val TrenditColors = lightColorScheme(
    primary = TrenditCoral,
    onPrimary = androidx.compose.ui.graphics.Color.White,
    secondary = TrenditInk,
    background = TrenditCanvas,
    surface = TrenditSurface,
    onSurface = TrenditInk
)

@Composable
fun TrenditTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = TrenditColors,
        typography = androidx.compose.material3.Typography(),
        content = content
    )
}
