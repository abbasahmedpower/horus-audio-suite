package com.horus.audiocompanion.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.horus.audiocompanion.R
import com.horus.audiocompanion.ai.AiEnhancementUiState
import com.horus.audiocompanion.ai.HorusAiEnhancementRuntimeState
import com.horus.audiocompanion.ai.HorusAudioEnhancementMode
import com.horus.audiocompanion.ui.theme.HorusDesignTokens

/**
 * HORUS OMNI Phase 4 — Capability-Aware 7-Mode Audio Enhancement Card (wired inside Tab 1 BOOST).
 * Visibly distinguishes STANDARD_DSP_ACTIVE, DSP_FALLBACK, AI_CONTROL_ACTIVE,
 * AI_AUDIO_PROCESSING_ACTIVE, and DISABLED_BY_USER. Never claims neural audio when fallback is active.
 */
@Composable
fun HorusAiEnhancementCard(
    enhancementState: AiEnhancementUiState,
    onSelectMode: (HorusAudioEnhancementMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
    ) {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceSm),
        ) {
            Text(
                text = stringResource(R.string.phase4_enhancement_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
            ) {
                HorusAudioEnhancementMode.entries.forEach { mode ->
                    val labelRes = when (mode) {
                        HorusAudioEnhancementMode.STANDARD_DSP -> R.string.phase4_mode_standard_dsp
                        HorusAudioEnhancementMode.AI_ENHANCED -> R.string.phase4_mode_ai_enhanced
                        HorusAudioEnhancementMode.VOICE_CLARITY -> R.string.phase4_mode_voice_clarity
                        HorusAudioEnhancementMode.MUSIC_DETAIL -> R.string.phase4_mode_music_detail
                        HorusAudioEnhancementMode.BASS_CONTROL -> R.string.phase4_mode_bass_control
                        HorusAudioEnhancementMode.DYNAMIC_LOUDNESS -> R.string.phase4_mode_dynamic_loudness
                        HorusAudioEnhancementMode.ADAPTIVE_SOUND -> R.string.phase4_mode_adaptive_sound
                    }
                    FilterChip(
                        selected = enhancementState.selectedMode == mode,
                        onClick = { onSelectMode(mode) },
                        label = { Text(stringResource(labelRes), maxLines = 1, softWrap = false) },
                    )
                }
            }

            val stateColor = when (enhancementState.runtimeState) {
                HorusAiEnhancementRuntimeState.AI_AUDIO_PROCESSING_ACTIVE,
                HorusAiEnhancementRuntimeState.AI_CONTROL_ACTIVE,
                HorusAiEnhancementRuntimeState.DEVICE_INFERENCE_VERIFIED,
                -> MaterialTheme.colorScheme.primary
                HorusAiEnhancementRuntimeState.DSP_FALLBACK,
                HorusAiEnhancementRuntimeState.MODEL_NOT_FOUND,
                -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }

            Text(
                text = stringResource(
                    R.string.phase4_enhancement_state_fmt,
                    enhancementState.runtimeState.name,
                    enhancementState.activeBackendLabel,
                ),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = stateColor,
            )

            val roleRes = when {
                enhancementState.aiProcessesPcm -> R.string.phase4_role_neural_pcm
                enhancementState.aiControlsDsp -> R.string.phase4_role_ai_control
                enhancementState.fallbackActive -> R.string.phase4_role_dsp_fallback
                else -> R.string.phase4_role_standard_dsp
            }
            Text(
                text = stringResource(roleRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
