package com.horus.audiocompanion.ui.components

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.horus.audiocompanion.R
import com.horus.audiocompanion.bluetooth.EarbudsImageRepository
import com.horus.audiocompanion.bluetooth.EarbudsImageSlot
import com.horus.audiocompanion.bluetooth.PersistedImageLoadState
import com.horus.audiocompanion.bluetooth.PersistedSlotResult
import com.horus.audiocompanion.bluetooth.ResolvedEarbudsIdentity
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun EarbudsFourViewGallery(
    identity: ResolvedEarbudsIdentity,
    @DrawableRes bundledDrawableRes: Int,
    allowMobileData: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val modelKey = identity.modelId ?: identity.displayName
    val repo = remember(context) { EarbudsImageRepository.fromContext(context) }

    var isLoading by remember(modelKey, identity.images) { mutableStateOf(true) }
    var isFetchingRemote by remember { mutableStateOf(false) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }
    var pendingPickSlot by remember { mutableStateOf<EarbudsImageSlot?>(null) }
    var slotResults by remember(modelKey, identity.images) {
        mutableStateOf<Map<EarbudsImageSlot, PersistedSlotResult>>(emptyMap())
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        val slot = pendingPickSlot
        pendingPickSlot = null
        if (uri != null && slot != null) {
            scope.launch {
                val saved = withContext(Dispatchers.IO) {
                    val bytes = runCatching {
                        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    }.getOrNull() ?: return@withContext null
                    repo.saveCustomOrFetchedPhoto(
                        modelId = modelKey,
                        slot = slot,
                        bytes = bytes,
                        sourceUrl = uri.toString(),
                        license = "User Gallery",
                        sourcePage = "Local Device",
                    )
                }
                if (saved != null) {
                    reloadNonce++
                    feedbackMessage = context.getString(R.string.earbud_photo_saved_fmt, slot.fileStem)
                }
            }
        }
    }

    LaunchedEffect(modelKey, identity.images, allowMobileData, reloadNonce) {
        isLoading = true
        val current = repo.resolveAllSlots(
            modelId = modelKey,
            images = identity.images,
            allowMobileData = allowMobileData,
        )
        if (current.values.none { it.loadState == PersistedImageLoadState.PERSISTENT_LOCAL }) {
            val fetchedCount = repo.fetchOwnerArtworkCatalogForModel(modelKey, allowMobileData = allowMobileData)
            slotResults = if (fetchedCount > 0) {
                repo.resolveAllSlots(modelKey, identity.images, allowMobileData)
            } else {
                current
            }
        } else {
            slotResults = current
        }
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
                onClick = {
                    pendingPickSlot = EarbudsImageSlot.FULL
                    photoPickerLauncher.launch("image/*")
                },
                modifier = Modifier.weight(1f),
            )
            EarbudsSlotTile(
                label = stringResource(R.string.earbud_view_left),
                deviceName = identity.displayName,
                result = slotResults[EarbudsImageSlot.LEFT],
                bundledDrawableRes = bundledDrawableRes,
                isLoading = isLoading,
                onClick = {
                    pendingPickSlot = EarbudsImageSlot.LEFT
                    photoPickerLauncher.launch("image/*")
                },
                modifier = Modifier.weight(1f),
            )
            EarbudsSlotTile(
                label = stringResource(R.string.earbud_view_right),
                deviceName = identity.displayName,
                result = slotResults[EarbudsImageSlot.RIGHT],
                bundledDrawableRes = bundledDrawableRes,
                isLoading = isLoading,
                onClick = {
                    pendingPickSlot = EarbudsImageSlot.RIGHT
                    photoPickerLauncher.launch("image/*")
                },
                modifier = Modifier.weight(1f),
            )
            EarbudsSlotTile(
                label = stringResource(R.string.earbud_view_case),
                deviceName = identity.displayName,
                result = slotResults[EarbudsImageSlot.CASE],
                bundledDrawableRes = bundledDrawableRes,
                isLoading = isLoading,
                onClick = {
                    pendingPickSlot = EarbudsImageSlot.CASE
                    photoPickerLauncher.launch("image/*")
                },
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                enabled = !isFetchingRemote,
                onClick = {
                    isFetchingRemote = true
                    feedbackMessage = null
                    scope.launch {
                        val query = listOfNotNull(identity.brand, identity.displayName)
                            .joinToString(" ")
                            .trim()
                        val fetched = withContext(Dispatchers.IO) {
                            repo.autoFetchWikimediaPhoto(modelKey, query, allowMobileData = true)
                        }
                        isFetchingRemote = false
                        if (fetched != null) {
                            reloadNonce++
                            feedbackMessage = context.getString(R.string.earbud_photo_saved_fmt, EarbudsImageSlot.FULL.fileStem)
                        } else {
                            feedbackMessage = context.getString(R.string.earbud_photo_fetch_failed)
                        }
                    }
                },
            ) {
                Text(
                    stringResource(
                        if (isFetchingRemote) R.string.earbud_fetching_photo else R.string.earbud_auto_fetch_btn,
                    ),
                )
            }
        }
        Text(
            text = feedbackMessage ?: stringResource(R.string.earbud_pick_photo_hint),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val contentDesc = stringResource(R.string.earbud_view_desc_fmt, deviceName, label)
    val context = LocalContext.current
    val localFile = result?.file?.takeIf { it.exists() }

    Card(
        modifier = modifier.clickable(onClick = onClick),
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
            } else if (localFile != null) {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(localFile)
                        .crossfade(true)
                        .build(),
                    contentDescription = contentDesc,
                    placeholder = painterResource(bundledDrawableRes),
                    error = painterResource(bundledDrawableRes),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(12.dp)),
                )
            } else {
                Icon(
                    painter = painterResource(bundledDrawableRes),
                    contentDescription = contentDesc,
                    tint = Color.Unspecified,
                    modifier = Modifier.size(40.dp),
                )
            }
            val provBadge = result?.provenance?.takeIf { localFile != null }
            Text(
                text = if (provBadge != null) "$label · $provBadge" else label,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
        }
    }
}
