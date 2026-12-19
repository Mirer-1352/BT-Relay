package com.blelay.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Light = lightColorScheme(
    primary = Color(0xff215cd5), onPrimary = Color.White,
    primaryContainer = Color(0xffe3ecff), onPrimaryContainer = Color(0xff1648ad),
    secondary = Color(0xff057b67), onSecondary = Color.White,
    secondaryContainer = Color(0xffd8f6ea), onSecondaryContainer = Color(0xff00563f),
    background = Color(0xfff2f5fa), surface = Color.White,
    surfaceContainer = Color(0xfff1f5fb), surfaceContainerLow = Color.White,
    surfaceContainerHigh = Color(0xfff2f5fa), surfaceContainerHighest = Color(0xffe6ecf5),
    surfaceVariant = Color(0xffeaf0f8), onSurfaceVariant = Color(0xff54647c),
    onSurface = Color(0xff11233d), onBackground = Color(0xff11233d),
    outline = Color(0xff708099), outlineVariant = Color(0xffdae2ee),
    error = Color(0xffaa322b), errorContainer = Color(0xffffe7e3), onErrorContainer = Color(0xff87221d)
)
private val Dark = darkColorScheme(
    primary = Color(0xffa9c7ff), onPrimary = Color(0xff062f76),
    primaryContainer = Color(0xff243f70), onPrimaryContainer = Color(0xffcee1ff),
    secondary = Color(0xff63dfbd), onSecondary = Color(0xff063b30),
    secondaryContainer = Color(0xff113f39), onSecondaryContainer = Color(0xff98ebd4),
    background = Color(0xff0a111d), surface = Color(0xff141f31),
    surfaceContainer = Color(0xff1b2a40), surfaceContainerLow = Color(0xff142136),
    surfaceContainerHigh = Color(0xff1c2b3f), surfaceContainerHighest = Color(0xff26384e),
    surfaceVariant = Color(0xff213149), onSurfaceVariant = Color(0xffadbed6),
    onSurface = Color(0xffedf4ff), onBackground = Color(0xffedf4ff),
    outline = Color(0xff8698b7), outlineVariant = Color(0xff2a3c52)
)

@Composable
fun BleRelayTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)
