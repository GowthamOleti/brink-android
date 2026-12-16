@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

// Keep each silhouette paired with its stored palette index in both the picker and preview.
private val collectionShapes = listOf(
    MaterialShapes.Cookie4Sided, MaterialShapes.Sunny, MaterialShapes.Flower, MaterialShapes.Clover4Leaf,
    MaterialShapes.Gem, MaterialShapes.Cookie9Sided, MaterialShapes.SoftBurst, MaterialShapes.PuffyDiamond,
)

@Composable
internal fun BrinkCollectionFields(
    icon: ImageVector, label: String, name: String, onName: (String) -> Unit,
    color: Int?, onColor: (Int?) -> Unit, suggestion: String? = null,
) {
    val focus = LocalFocusManager.current
    val fill by animateColorAsState(color?.let { BrinkFolderColors.palette.getOrNull(it) }?.let { Color(it) }
        ?: MaterialTheme.colorScheme.inverseSurface, MaterialTheme.motionScheme.fastEffectsSpec(), label = "Collection colour")
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
            BrinkMorphingBadge(MaterialShapes.Circle, color?.let(collectionShapes::getOrNull) ?: MaterialShapes.Cookie6Sided, fill, size = 64.dp) {
                Icon(icon, null, Modifier.size(32.dp), tint = BrinkArtworkTones.ink(fill))
            }
            OutlinedTextField(name, { onName(it.take(80)) }, modifier = Modifier.weight(1f), singleLine = true,
                shape = MaterialTheme.shapes.large, textStyle = MaterialTheme.typography.titleMediumEmphasized,
                label = { Text(label) }, placeholder = suggestion?.let { { Text(it, maxLines = 1) } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
        }
        BrinkFolderColorPicker(color) { focus.clearFocus(); onColor(it) }
    }
}

@Composable
internal fun BrinkFolderColorPicker(selected: Int?, onSelect: (Int?) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    fun choose(index: Int?) {
        feedback(BrinkHaptic.Selection)
        onSelect(index)
    }
    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space100), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.brink_ui_colour_3a9dfa), Modifier.weight(1f),
                style = MaterialTheme.typography.titleMediumEmphasized)
            FilterChip(selected = selected == null, onClick = { choose(null) },
                label = { Text(stringResource(R.string.brink_ui_none_dc937b)) },
                leadingIcon = if (selected == null) { { Icon(BrinkSymbols.Check, null, Modifier.size(18.dp)) } } else null,
                shapes = FilterChipDefaults.shapes())
        }
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space150)) {
                val palette = BrinkFolderColors.palette
                val columns = when {
                    maxWidth >= 48.dp * palette.size -> palette.size
                    maxWidth >= 192.dp -> 4
                    else -> 2
                }
                Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    for (start in palette.indices step columns) {
                        Row(Modifier.fillMaxWidth()) {
                            for (index in start until minOf(start + columns, palette.size)) {
                                CollectionSwatch(index, selected == index, Modifier.weight(1f)) { choose(index) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CollectionSwatch(index: Int, checked: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val swatch = Color(BrinkFolderColors.palette[index])
    val size by animateDpAsState(if (checked) 46.dp else 38.dp,
        MaterialTheme.motionScheme.fastSpatialSpec(), label = "Swatch size")
    Box(modifier.height(48.dp).clip(MaterialTheme.shapes.medium)
        .selectable(checked, role = Role.RadioButton, onClick = onClick)
        .semantics { contentDescription = BrinkFolderColors.names[index] },
        contentAlignment = Alignment.Center) {
        BrinkShapedBadge(collectionShapes[index], swatch, size = size) {
            if (checked) Icon(BrinkSymbols.Check, null, tint = BrinkArtworkTones.ink(swatch))
        }
    }
}
