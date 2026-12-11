package com.horus.audiocompanion.ui.components

import android.graphics.BitmapFactory
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.horus.audiocompanion.R
import com.horus.audiocompanion.bluetooth.EarbudsImageRepository
import com.horus.audiocompanion.bluetooth.EarbudsImageSlot
import com.horus.audiocompanion.bluetooth.PersistedImageLoadState
import com.horus.audiocompanion.bluetooth.PersistedSlotResult
import com.horus.audiocompanion.bluetooth.ResolvedEarbudsIdentity
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun EarbudsFourViewGallery(
    identity: ResolvedEarbudsIdentity,
    @DrawableRes bundledDrawableRes: Int,
    allowMobileData: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var isLoading by remember(identity.modelId, identity.images) { mutableStateOf(true) }
    var slotResults by remember(identity.modelId, identity.images) {
        mutableStateOf<Map<EarbudsImageSlot, PersistedSlotResult>>(emptyMap())
    }

    LaunchedEffect(identity.modelId, identity.images, allowMobileData) {
        isLoading = true
        val modelKey = identity.modelId ?: identity.displayName
        val repo = EarbudsImageRepository.fromContext(context)
        slotResults = repo.resolveAllSlots(
            modelId = modelKey,
            images = identity.images,
            allowMobileData = allowMobileData,
        )
        isLoading = false
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
        ) {
            EarbudsSlotTile(
                label = stringResource(R.string.earbud_view_full),
                deviceName = identity.displayName,
                result = slotResults[EarbudsImageSlot.FULL],
                bundledDrawableRes = bundledDrawableRes,
                isLoading = isLoading,
                modifier = Modifier.weight(1f),
            )
            EarbudsSlotTile(
                label = stringResource(R.string.earbud_view_left),
                deviceName = identity.displayName,
                result = slotResults[EarbudsImageSlot.LEFT],
                bundledDrawableRes = bundledDrawableRes,
                isLoading = isLoading,
                modifier = Modifier.weight(1f),
            )
            EarbudsSlotTile(
                label = stringResource(R.string.earbud_view_right),
                deviceName = identity.displayName,
                result = slotResults[EarbudsImageSlot.RIGHT],
                bundledDrawableRes = bundledDrawableRes,
                isLoading = isLoading,
                modifier = Modifier.weight(1f),
            )
            EarbudsSlotTile(
                label = stringResource(R.string.earbud_view_case),
                deviceName = identity.displayName,
                result = slotResults[EarbudsImageSlot.CASE],
                bundledDrawableRes = bundledDrawableRes,
                isLoading = isLoading,
                modifier = Modifier.weight(1f),
            )
        }
        val anyRemotePersisted = slotResults.values.any { it.loadState == PersistedImageLoadState.PERSISTENT_LOCAL }
        if (!isLoading && !anyRemotePersisted) {
            Text(
                text = stringResource(R.string.earbud_images_fallback_note),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun EarbudsSlotTile(
    label: String,
    deviceName: String,
    result: PersistedSlotResult?,
    @DrawableRes bundledDrawableRes: Int,
    isLoading: Boolean,
    modifier: Modifier = Modifier,
) {
    val contentDesc = stringResource(R.string.earbud_view_desc_fmt, deviceName, label)
    var decodedBitmap by remember(result?.file?.absolutePath) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(result?.file?.absolutePath) {
        val file = result?.file
        decodedBitmap = if (file != null && file.exists()) {
            withContext(Dispatchers.IO) {
                runCatching { BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() }.getOrNull()
            }
        } else {
            null
        }
    }

    Card(
        modifier = modifier,
        shape = RoundedCornerShape(HorusDesignTokens.RadiusTile),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(HorusDesignTokens.SpaceXs),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
        ) {
            if (isLoading) {
                val transition = rememberInfiniteTransition(label = "earbud_shimmer")
                val alpha by transition.animateFloat(
                    initialValue = 0.25f,
                    targetValue = 0.65f,
                    animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
                    label = "earbud_shimmer_alpha",
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clip(RoundedCornerShape(HorusDesignTokens.RadiusButton))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = alpha)),
                )
            } else if (decodedBitmap != null) {
                Image(
                    bitmap = decodedBitmap!!,
                    contentDescription = contentDesc,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(48.dp),
                )
            } else {
                Icon(
                    painter = painterResource(bundledDrawableRes),
                    contentDescription = contentDesc,
                    tint = Color.Unspecified,
                    modifier = Modifier.size(40.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
        }
    }
}
