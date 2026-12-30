package org.lizardapps.mqtt.ui

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color

// The night colours of the Lizard applications, with the violet of this one.
val Accent = Color(0xFFB79CFF)
val Dim = Color(0xFF8F9DB3)
val Line = Color(0xFF223047)
val Raised = Color(0xFF141D2E)
val Selected = Color(0xFF2A2350)
val Warn = Color(0xFFFFB84D)
val Good = Color(0xFF5EE08A)
val Bad = Color(0xFFFF8078)
val Colors = darkColorScheme(
    primary = Accent, onPrimary = Color(0xFF0B1424), background = Color(0xFF05070F), surface = Color(0xFF0B1220), surfaceContainer = Raised,
    surfaceContainerHigh = Raised, secondaryContainer = Selected, onSecondaryContainer = Color(0xFFDFE6F0), outline = Line, outlineVariant = Line,
    onSurface = Color(0xFFDFE6F0), onBackground = Color(0xFFDFE6F0), onSurfaceVariant = Dim, error = Bad,
)
