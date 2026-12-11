package com.horus.audiocompanion.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.ui.theme.HorusDesignTokens

enum class HorusScreenStateKind {
    LOADING,
    EMPTY,
    ERROR,
    PERMISSION_NEEDED,
    OFFLINE,
}

/**
 * Unified rounded state card ensuring ZERO blank screens across HORUS (Task 5).
 * Supports Loading, Empty, Error, Permission-Needed, and Offline states with >= 48dp
 * accessible action buttons and full RTL/200% font-scale safety.
 */
@Composable
fun HorusScreenStateCard(
    kind: HorusScreenStateKind,
    modifier: Modifier = Modifier,
    title: String? = null,
    description: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val resolvedTitle = title ?: when (kind) {
        HorusScreenStateKind.LOADING -> stringResource(R.string.state_loading_title)
        HorusScreenStateKind.EMPTY -> stringResource(R.string.state_empty_title)
        HorusScreenStateKind.ERROR -> stringResource(R.string.state_error_title)
        HorusScreenStateKind.PERMISSION_NEEDED -> stringResource(R.string.state_permission_title)
        HorusScreenStateKind.OFFLINE -> stringResource(R.string.state_offline_title)
    }
    val resolvedDesc = description ?: when (kind) {
        HorusScreenStateKind.LOADING -> stringResource(R.string.state_loading_desc)
        HorusScreenStateKind.OFFLINE -> stringResource(R.string.state_offline_desc)
        else -> ""
    }
    val containerColor = when (kind) {
        HorusScreenStateKind.ERROR -> MaterialTheme.colorScheme.errorContainer
        HorusScreenStateKind.PERMISSION_NEEDED -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = when (kind) {
        HorusScreenStateKind.ERROR -> MaterialTheme.colorScheme.onErrorContainer
        HorusScreenStateKind.PERMISSION_NEEDED -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
        colors = CardDefaults.cardColors(
            containerColor = containerColor,
            contentColor = contentColor,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = HorusDesignTokens.ElevationFlat),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(HorusDesignTokens.SpaceXl),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
            ) {
                when (kind) {
                    HorusScreenStateKind.LOADING -> CircularProgressIndicator(
                        modifier = Modifier.size(28.dp),
                        strokeWidth = 3.dp,
                    )
                    HorusScreenStateKind.EMPTY -> Icon(
                        imageVector = Icons.Rounded.Inbox,
                        contentDescription = null,
                        modifier = Modifier.size(28.dp),
                    )
                    HorusScreenStateKind.ERROR -> Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        modifier = Modifier.size(28.dp),
                    )
                    HorusScreenStateKind.PERMISSION_NEEDED -> Icon(
                        imageVector = Icons.Rounded.LockOpen,
                        contentDescription = null,
                        modifier = Modifier.size(28.dp),
                    )
                    HorusScreenStateKind.OFFLINE -> Icon(
                        imageVector = Icons.Rounded.CloudOff,
                        contentDescription = null,
                        modifier = Modifier.size(28.dp),
                    )
                }
                Text(
                    text = resolvedTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (resolvedDesc.isNotBlank()) {
                Text(
                    text = resolvedDesc,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (onAction != null && !actionLabel.isNullOrBlank()) {
                Button(
                    onClick = onAction,
                    shape = RoundedCornerShape(HorusDesignTokens.RadiusButton),
                    modifier = Modifier.defaultMinSize(minHeight = HorusDesignTokens.MinTouchTarget),
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}
