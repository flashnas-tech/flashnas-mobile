package com.hea.cli.mobile.ui.localization

import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext

// Dialog, ModalBottomSheet and Popup install their own Android context and
// configuration. Carry only product resources across those window boundaries.
internal val LocalAppResources = compositionLocalOf<Resources?> { null }

@Composable
@ReadOnlyComposable
internal fun appResources(): Resources {
    LocalAppResources.current?.let { return it }
    // Other brands and isolated previews keep platform resource resolution.
    LocalConfiguration.current
    return LocalContext.current.resources
}

@Composable
@ReadOnlyComposable
internal fun stringResource(@StringRes id: Int): String = appResources().getString(id)

@Composable
@ReadOnlyComposable
internal fun stringResource(@StringRes id: Int, vararg formatArgs: Any): String =
    appResources().getString(id, *formatArgs)

@Composable
@ReadOnlyComposable
internal fun pluralStringResource(@PluralsRes id: Int, count: Int, vararg formatArgs: Any): String =
    if (formatArgs.isEmpty()) appResources().getQuantityString(id, count)
    else appResources().getQuantityString(id, count, *formatArgs)
