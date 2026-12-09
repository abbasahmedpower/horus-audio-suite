package com.horus.audiocompanion.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.horus.audiocompanion.BuildConfig
import com.horus.audiocompanion.R
import com.horus.audiocompanion.ui.theme.HorusDesignTokens

data class OssLicenseItem(
    val library: String,
    val licenseName: String,
    val notice: String,
)

private val HORUS_OSS_LICENSES = listOf(
    OssLicenseItem(
        library = "AndroidX, Jetpack Compose, Media3 ExoPlayer, Room, DataStore, Security-Crypto, Hilt",
        licenseName = "Apache License 2.0",
        notice = "Copyright The Android Open Source Project / Google LLC. Licensed under the Apache License, Version 2.0.",
    ),
    OssLicenseItem(
        library = "Kotlin Standard Library & Kotlinx Coroutines",
        licenseName = "Apache License 2.0",
        notice = "Copyright JetBrains s.r.o. and Kotlin Programming Language contributors.",
    ),
    OssLicenseItem(
        library = "Rust Core & horus-dsp (std / core)",
        licenseName = "MIT / Apache-2.0 Dual License",
        notice = "Rust standard library components dual-licensed under MIT and Apache-2.0.",
    ),
    OssLicenseItem(
        library = "Audio EQ Cookbook / Signal Processing References & JUnit",
        licenseName = "BSD-3-Clause / Eclipse Public License",
        notice = "Used strictly as clean-room mathematical references and JVM unit-testing infrastructure.",
    ),
)

@Composable
fun InfoScreen() {
    val context = LocalContext.current
    val scrollState = rememberScrollState()
    var showLicensesDialog by remember { mutableStateOf(false) }

    if (showLicensesDialog) {
        AlertDialog(
            onDismissRequest = { showLicensesDialog = false },
            title = { Text("Open-Source Licenses", fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    HORUS_OSS_LICENSES.forEach { lic ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(lic.library, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(lic.licenseName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            Text(lic.notice, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLicensesDialog = false }) {
                    Text(stringResource(R.string.action_close))
                }
            },
        )
    }

    val gradientBrush = Brush.verticalGradient(
        colors = listOf(
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.24f),
            MaterialTheme.colorScheme.background,
        ),
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(gradientBrush),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(horizontal = HorusDesignTokens.PageMargin, vertical = HorusDesignTokens.SpaceLg),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Surface(
                modifier = Modifier
                    .size(104.dp)
                    .clip(CircleShape),
                color = MaterialTheme.colorScheme.surfaceVariant,
                tonalElevation = 8.dp,
            ) {
                Image(
                    painter = painterResource(id = R.drawable.horus_logo),
                    contentDescription = "HORUS Audio Suite Logo",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = stringResource(R.string.app_title),
                    fontSize = 24.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = "Version ${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
            ) {
                Column(
                    modifier = Modifier
                        .padding(18.dp)
                        .fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.info_developer_label).uppercase(),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        letterSpacing = 1.5.sp,
                    )
                    Text(
                        text = "Eng. Abbas AboAlatta",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = "CyberHorus Tech • ${stringResource(R.string.info_tagline)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("Architecture & Safety Guarantees", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text("• Read-only BLE telemetry: zero undocumented GATT or earbud NVRAM writes.")
                    Text("• Hard peak limiter enforced on HORUS Path A PCM DSP and Rust horus-dsp (-0.3 dBFS).")
                    Text("• Encrypted IPTV credential storage (EncryptedSharedPreferences); zero default streams.")
                    Text("• Honest UI states: never claims active boost without verified AudioEffect control.")
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                shape = RoundedCornerShape(HorusDesignTokens.RadiusCard),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Legal, Licenses & Links", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Button(
                        onClick = { showLicensesDialog = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Open-Source Licenses (Apache 2.0 / BSD / MIT)") }
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/abbasahmedpower/horus-audio-suite/blob/main/PRIVACY.md")),
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Privacy Policy") }
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/abbasahmedpower/horus-audio-suite")),
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.about_github_btn)) }
                    OutlinedButton(
                        onClick = {
                            val mail = Intent(Intent.ACTION_SENDTO).apply {
                                data = Uri.parse("mailto:abbasahmedower@gmail.com")
                                putExtra(Intent.EXTRA_SUBJECT, "HORUS Audio Suite ${BuildConfig.VERSION_NAME} Feedback")
                            }
                            runCatching { context.startActivity(mail) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.feedback_btn)) }
                }
            }
        }
    }
}
