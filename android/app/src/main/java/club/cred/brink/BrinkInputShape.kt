package club.cred.brink

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Shape

/** Match Search's generous corners while keeping native field decoration and behavior. */
@Composable
internal fun brinkInputShape(): Shape = MaterialTheme.shapes.extraLarge
