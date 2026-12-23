package com.nihil.music.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nihil.music.core.theme.ArcaneAmethyst
import com.nihil.music.core.theme.ArcaneAmethystGlow
import com.nihil.music.core.theme.ArcaneSurface
import com.nihil.music.core.theme.AstralCyan
import com.nihil.music.core.theme.CelestialGold
import com.nihil.music.core.theme.DuskSlate
import com.nihil.music.core.theme.MidnightIndigo
import com.nihil.music.core.theme.MistLavender
import com.nihil.music.core.theme.StarlightWhite

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EqualizerBottomSheet(
    state: EqualizerUiState,
    onDismiss: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onSelectPreset: (EqPreset) -> Unit,
    onChangeBand: (bandIndex: Int, levelMb: Int) -> Unit,
    onChangeBassBoost: (Int) -> Unit,
    onToggleAutoHeadroom: (Boolean) -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MidnightIndigo,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.GraphicEq, null, tint = AstralCyan, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Эквалайзер", style = MaterialTheme.typography.titleLarge, color = StarlightWhite)
                    Text(
                        text = when {
                            !state.isSupported -> "Включите любой трек для активации EQ"
                            state.usingStudioDsp -> "Студийный DSP (без просадок громкости на Bluetooth)"
                            else -> "Авто-баланс громкости для Bluetooth"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MistLavender,
                    )
                }
                Switch(
                    checked = state.enabled,
                    onCheckedChange = onToggleEnabled,
                    colors = SwitchDefaults.colors(checkedTrackColor = ArcaneAmethyst),
                )
            }

            Spacer(Modifier.height(14.dp))

            // Presets row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                EqPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = state.activePreset == preset,
                        onClick = { onSelectPreset(preset) },
                        label = { Text(preset.label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ArcaneAmethyst,
                            selectedLabelColor = StarlightWhite,
                            containerColor = ArcaneSurface,
                            labelColor = MistLavender,
                        ),
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            // Frequency bands
            val bands = state.bands
            if (bands.isEmpty()) {
                Text(
                    text = "Полосы частот появятся после запуска воспроизведения.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = DuskSlate,
                    modifier = Modifier.padding(vertical = 18.dp),
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(ArcaneSurface.copy(alpha = 0.72f))
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    bands.forEach { band ->
                        val db = band.levelMb / 100f
                        val dbText = String.format(java.util.Locale.US, "%+.0f дБ", db)
                        val freqText = if (band.centerFreqHz >= 1000) {
                            String.format(java.util.Locale.US, "%.1f кГц", band.centerFreqHz / 1000f)
                        } else {
                            "${band.centerFreqHz} Гц"
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = freqText,
                                style = MaterialTheme.typography.labelMedium,
                                color = MistLavender,
                                modifier = Modifier.width(62.dp),
                            )
                            Slider(
                                value = band.levelMb.toFloat(),
                                onValueChange = { onChangeBand(band.index, it.toInt()) },
                                valueRange = state.minLevelMb.toFloat()..state.maxLevelMb.toFloat(),
                                enabled = state.enabled,
                                modifier = Modifier.weight(1f),
                                colors = SliderDefaults.colors(
                                    thumbColor = if (state.enabled) CelestialGold else DuskSlate,
                                    activeTrackColor = ArcaneAmethystGlow,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.12f),
                                ),
                            )
                            Text(
                                text = dbText,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (state.enabled && band.levelMb != 0) AstralCyan else DuskSlate,
                                textAlign = TextAlign.End,
                                modifier = Modifier.width(48.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Bass boost slider
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(ArcaneSurface.copy(alpha = 0.72f))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Бас",
                    style = MaterialTheme.typography.titleMedium,
                    color = StarlightWhite,
                    modifier = Modifier.width(56.dp),
                )
                Slider(
                    value = state.bassBoostStrength.toFloat(),
                    onValueChange = { onChangeBassBoost(it.toInt()) },
                    valueRange = 0f..1000f,
                    enabled = state.enabled,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(
                        thumbColor = if (state.enabled) AstralCyan else DuskSlate,
                        activeTrackColor = AstralCyan,
                        inactiveTrackColor = Color.White.copy(alpha = 0.12f),
                    ),
                )
                Text(
                    text = "${state.bassBoostStrength / 10}%",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (state.enabled && state.bassBoostStrength > 0) CelestialGold else DuskSlate,
                    textAlign = TextAlign.End,
                    modifier = Modifier.width(46.dp),
                )
            }

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(ArcaneSurface.copy(alpha = 0.55f))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Анти-клип (авто-запас)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = StarlightWhite,
                    )
                    Text(
                        text = if (state.autoHeadroomEnabled && state.headroomCompensationDb <= -0.5f) {
                            String.format(
                                java.util.Locale.US,
                                "Снижает общую громкость на %.1f дБ, чтобы убрать хрип на максимуме",
                                state.headroomCompensationDb,
                            )
                        } else {
                            "Выкл — при подъёме одной частоты остальные не приглушаются"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MistLavender.copy(alpha = 0.8f),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = state.autoHeadroomEnabled,
                    onCheckedChange = onToggleAutoHeadroom,
                    enabled = state.enabled,
                    colors = SwitchDefaults.colors(checkedTrackColor = ArcaneAmethyst),
                )
            }
        }
    }
}
