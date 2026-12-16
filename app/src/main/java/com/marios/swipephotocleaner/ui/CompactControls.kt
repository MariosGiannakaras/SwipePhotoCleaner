package com.marios.swipephotocleaner.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import com.marios.swipephotocleaner.data.ScanCacheMode
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.History
import com.marios.swipephotocleaner.core.SortRange
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/** Compact visual density without overriding Material's accessible menu-item
 * minimum, focus, ripple, enabled state, or wrapping at larger font scales. */
@Composable
internal fun CompactMenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    enabled: Boolean = true
) {
    DropdownMenuItem(
        text = { ProvideTextStyle(MaterialTheme.typography.bodyMedium) { text() } },
        onClick = onClick,
        modifier = modifier,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 12.dp)
    )
}

@Composable
internal fun CompactMenuCheck(selected: Boolean) {
    Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
        if (selected) Icon(Icons.Default.Check, contentDescription = "Selected",
            tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
    }
}

/** Shared compact action icon; the adjacent text remains the accessible label. */
@Composable
internal fun CompactMenuIcon(icon: ImageVector) {
    Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
    }
}

/** Navigation Close and explicit Cancel use distinct text/actions. */
@Composable
internal fun CompactScanAction(label: String, icon: ImageVector, onClick: () -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true) {
    TextButton(onClick = onClick, modifier = modifier.heightIn(min = 48.dp), enabled = enabled,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
        CompactMenuIcon(icon)
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

/** Same date categories in Sort and standalone Compare. */
internal fun dateRangeMenuIcon(range: SortRange): ImageVector = when (range) {
    SortRange.ALL -> Icons.Default.Collections
    SortRange.WEEK, SortRange.MONTH, SortRange.YEAR -> Icons.Default.AccessTime
    SortRange.THIS_MONTH, SortRange.THIS_YEAR, SortRange.CUSTOM -> Icons.Default.DateRange
    SortRange.SINCE_LAST -> Icons.Default.History
}
internal fun startsDateMenuSection(range: SortRange): Boolean =
    range == SortRange.THIS_MONTH || range == SortRange.CUSTOM

/** One compact anchor in the existing action row. Rare reset actions stay
 * inside the menu, not in persistent controls or the photo viewport. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ScanOptionsMenu(tag: String, onSelect: (ScanCacheMode) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }, modifier = Modifier.testTag(tag).heightIn(min = 48.dp),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
            CompactMenuIcon(Icons.Default.Refresh)
            Spacer(Modifier.width(6.dp))
            Text("Rescan", style = MaterialTheme.typography.labelLarge)
            Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false },
            modifier = Modifier.testTag("$tag:menu").semantics { testTagsAsResourceId = true }) {
            fun select(mode: ScanCacheMode) { expanded = false; onSelect(mode) }
            CompactMenuItem(text = { Text("Rescan") }, onClick = { select(ScanCacheMode.REUSE) },
                modifier = Modifier.testTag("$tag:reuse").semantics { testTagsAsResourceId = true }, leadingIcon = { CompactMenuIcon(Icons.Default.Refresh) })
            CompactMenuItem(text = { Text("Full rescan") }, onClick = { select(ScanCacheMode.FRESH) },
                modifier = Modifier.testTag("$tag:fresh").semantics { testTagsAsResourceId = true }, leadingIcon = { CompactMenuIcon(Icons.Default.History) })
            CompactMenuItem(text = { Text("Clear cache & rescan") }, onClick = { select(ScanCacheMode.CLEAR) },
                modifier = Modifier.testTag("$tag:clear").semantics { testTagsAsResourceId = true }, leadingIcon = { CompactMenuIcon(Icons.Default.DeleteSweep) })
        }
    }
}
