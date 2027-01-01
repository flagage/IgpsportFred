package com.example.igpsport.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// High-contrast palette: orange = main action, blue = Bluetooth/secondary, red = destructive.
val Orange = Color(0xFFE8541A)
val Blue = Color(0xFF5AA2FF)
val Danger = Color(0xFFFF7B72)
val Success = Color(0xFF1B6E2E)
val Ink = Color(0xFFFFFFFF)
val InkSoft = Color(0xFFD0D4DC)
val Page = Color(0xFF2B2E33)
val Card = Color(0xFF3A3E45)

private val Scheme = darkColorScheme(
    primary = Orange,
    onPrimary = Color.White,
    secondary = Blue,
    onSecondary = Color(0xFF0A1A33),
    background = Page,
    onBackground = Ink,
    surface = Card,
    onSurface = Ink,
    onSurfaceVariant = InkSoft,
    outline = Color(0xFF9AA1AD),
    error = Danger,
)

@Composable
fun AppTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = Scheme, content = content)

@Composable
fun cardColors() = CardDefaults.cardColors(containerColor = Card, contentColor = Ink)

@Composable
fun PrimaryButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    Button(
        onClick, modifier.heightIn(min = 52.dp), enabled,
        colors = ButtonDefaults.buttonColors(
            containerColor = Orange, contentColor = Color.White,
            disabledContainerColor = Color(0xFF4A4F58), disabledContentColor = Color(0xFF9AA1AD),
        ),
        content = content,
    )

@Composable
fun SecondaryButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    Button(
        onClick, modifier.heightIn(min = 44.dp), enabled,
        colors = ButtonDefaults.buttonColors(
            containerColor = Blue, contentColor = Color(0xFF0A1A33),
            disabledContainerColor = Color(0xFF4A4F58), disabledContentColor = Color(0xFF9AA1AD),
        ),
        content = content,
    )

@Composable
fun OutlineAction(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    OutlinedButton(
        onClick, modifier.heightIn(min = 44.dp), enabled,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = Blue, disabledContentColor = Color(0xFF9AA1AD)),
        border = BorderStroke(1.5.dp, if (enabled) Blue else Color(0xFF6B7380)),
        content = content,
    )

@Composable
fun DangerTextButton(onClick: () -> Unit, content: @Composable RowScope.() -> Unit) =
    TextButton(onClick, colors = ButtonDefaults.textButtonColors(contentColor = Danger), content = content)

@Composable
fun LinkButton(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) =
    TextButton(onClick, modifier, colors = ButtonDefaults.textButtonColors(contentColor = Blue), contentPadding = PaddingValues(8.dp), content = content)

@Composable
fun SectionTitle(text: String) = Text(text, style = MaterialTheme.typography.titleMedium, color = Ink)
