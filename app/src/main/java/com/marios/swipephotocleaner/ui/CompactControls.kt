package com.marios.swipephotocleaner.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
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
