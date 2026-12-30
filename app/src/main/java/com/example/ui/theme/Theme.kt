package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import com.example.domain.model.ThemePreference

private val LightColorScheme = lightColorScheme(
    primary = VaultTealPrimary,
    onPrimary = VaultTealOnPrimary,
    primaryContainer = VaultTealContainer,
    onPrimaryContainer = VaultTealOnContainer,
    secondary = ArchiveBrassSecondary,
    onSecondary = ArchiveBrassOnSecondary,
    secondaryContainer = ArchiveBrassContainer,
    onSecondaryContainer = ArchiveBrassOnContainer,
    tertiary = FolioSageTertiary,
    onTertiary = FolioSageOnTertiary,
    tertiaryContainer = FolioSageContainer,
    onTertiaryContainer = FolioSageOnContainer,
    background = AlabasterBackground,
    onBackground = InkOnBackground,
    surface = PaperSurface,
    onSurface = InkOnBackground,
    surfaceVariant = PaperSurfaceContainerLow,
    onSurfaceVariant = InkSecondary,
    surfaceContainerLowest = PaperSurfaceContainerLowest,
    surfaceContainerLow = PaperSurfaceContainerLow,
    surfaceContainer = PaperSurfaceContainer,
    surfaceContainerHigh = PaperSurfaceContainerHigh,
    surfaceContainerHighest = PaperSurfaceContainerHighest,
    outline = HairlineOutline,
    outlineVariant = HairlineOutlineVariant,
    error = AlertCrimson,
    errorContainer = AlertCrimsonContainer,
    onErrorContainer = AlertOnCrimsonContainer
)

private val DarkColorScheme = darkColorScheme(
    primary = VaultTealDarkPrimary,
    onPrimary = VaultTealDarkOnPrimary,
    primaryContainer = VaultTealDarkContainer,
    onPrimaryContainer = VaultTealDarkOnContainer,
    secondary = ArchiveBrassDarkSecondary,
    onSecondary = ArchiveBrassDarkOnSecondary,
    secondaryContainer = ArchiveBrassDarkContainer,
    onSecondaryContainer = ArchiveBrassDarkOnContainer,
    tertiary = FolioSageDarkTertiary,
    onTertiary = FolioSageDarkOnTertiary,
    tertiaryContainer = FolioSageDarkContainer,
    onTertiaryContainer = FolioSageDarkOnContainer,
    background = ObsidianBackground,
    onBackground = ObsidianOnBackground,
    surface = ObsidianSurface,
    onSurface = ObsidianOnBackground,
    surfaceVariant = ObsidianSurfaceContainerLow,
    onSurfaceVariant = ObsidianInkSecondary,
    surfaceContainerLowest = ObsidianSurfaceContainerLowest,
    surfaceContainerLow = ObsidianSurfaceContainerLow,
    surfaceContainer = ObsidianSurfaceContainer,
    surfaceContainerHigh = ObsidianSurfaceContainerHigh,
    surfaceContainerHighest = ObsidianSurfaceContainerHighest,
    outline = ObsidianOutline,
    outlineVariant = ObsidianOutlineVariant,
    error = AlertCrimsonDark,
    errorContainer = AlertCrimsonDarkContainer,
    onErrorContainer = AlertOnCrimsonDarkContainer
)

@Composable
fun DocVaultTheme(
    themePreference: ThemePreference = ThemePreference.SYSTEM,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themePreference) {
        ThemePreference.SYSTEM -> isSystemInDarkTheme()
        ThemePreference.LIGHT -> false
        ThemePreference.DARK -> true
    }

    MaterialTheme(
        colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme,
        typography = DocVaultTypography,
        shapes = DocVaultShapes,
        content = content
    )
}
