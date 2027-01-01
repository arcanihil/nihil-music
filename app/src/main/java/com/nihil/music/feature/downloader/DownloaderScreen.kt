package com.nihil.music.feature.downloader

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nihil.music.core.database.DownloadJobEntity
import com.nihil.music.core.theme.ArcaneAmethyst
import com.nihil.music.core.theme.ArcaneAmethystGlow
import com.nihil.music.core.theme.ArcaneGlassCard
import com.nihil.music.core.theme.ArcaneSectionTitle
import com.nihil.music.core.theme.ArcaneSurface
import com.nihil.music.core.theme.AstralCyan
import com.nihil.music.core.theme.CelestialGold
import com.nihil.music.core.theme.CrimsonAlert
import com.nihil.music.core.theme.DuskSlate
import com.nihil.music.core.theme.EmeraldRune
import com.nihil.music.core.theme.MidnightIndigo
import com.nihil.music.core.theme.MistLavender
import com.nihil.music.core.theme.StarlightWhite
import com.nihil.music.core.theme.VoidObsidian
import com.nihil.music.core.ui.TrackCoverArt

@Composable
fun DownloaderScreen(
    onOpenSettings: () -> Unit,
    viewModel: DownloaderViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val vkCaptureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data ?: return@rememberLauncherForActivityResult
            val streamUrl = data.getStringExtra(VkTrackCaptureActivity.EXTRA_STREAM_URL).orEmpty()
            val reloadTrackUrl = data.getStringExtra(VkTrackCaptureActivity.EXTRA_RELOAD_TRACK_URL).orEmpty()
            val oldJobId = data.getLongExtra(VkTrackCaptureActivity.EXTRA_JOB_ID, -1L)
            if (streamUrl.isNotBlank()) {
                viewModel.retryWithCapturedVkStream(
                    oldJobId = oldJobId,
                    sourceUrl = data.getStringExtra(VkTrackCaptureActivity.EXTRA_SOURCE_URL).orEmpty(),
                    streamUrl = streamUrl,
                    title = data.getStringExtra(VkTrackCaptureActivity.EXTRA_TITLE),
                    artist = data.getStringExtra(VkTrackCaptureActivity.EXTRA_ARTIST),
                    coverUrl = data.getStringExtra(VkTrackCaptureActivity.EXTRA_COVER_URL),
                )
            } else if (reloadTrackUrl.isNotBlank()) {
                viewModel.retryWithReloadTrackUrl(
                    oldJobId = oldJobId,
                    trackUrlWithHashes = reloadTrackUrl,
                    title = data.getStringExtra(VkTrackCaptureActivity.EXTRA_TITLE),
                    artist = data.getStringExtra(VkTrackCaptureActivity.EXTRA_ARTIST),
                )
            }
        }
    }
    val openVkCapture: (String, Long) -> Unit = { url, jobId ->
        val intent = Intent(context, VkTrackCaptureActivity::class.java).apply {
            putExtra(VkTrackCaptureActivity.EXTRA_TRACK_URL, url)
            putExtra(VkTrackCaptureActivity.EXTRA_JOB_ID, jobId)
        }
        vkCaptureLauncher.launch(intent)
    }
    val failedJobs = state.jobs.filter { it.status == DownloadJobEntity.STATUS_FAILED }
    val activeJobs = state.jobs
        .filter { it.status == DownloadJobEntity.STATUS_RUNNING || it.status == DownloadJobEntity.STATUS_QUEUED }
        .sortedBy { if (it.status == DownloadJobEntity.STATUS_RUNNING) 0 else 1 }

    val hasClearable = state.jobs.any {
        it.status in listOf(
            DownloadJobEntity.STATUS_COMPLETED,
            DownloadJobEntity.STATUS_FAILED,
            DownloadJobEntity.STATUS_CANCELLED,
        )
    }

    val headerBlock: @Composable () -> Unit = {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Загрузки",
                    style = MaterialTheme.typography.displayLarge,
                    color = StarlightWhite,
                )
                Text(
                    text = "Портал извлечения аудио из любых ссылок",
                    style = MaterialTheme.typography.bodySmall,
                    color = MistLavender,
                )
            }
            if (hasClearable) {
                IconButton(onClick = viewModel::clearFinished) {
                    Icon(Icons.Rounded.DeleteSweep, "Очистить завершённые", tint = MistLavender)
                }
            }
        }
    }

    val inputCardBlock: @Composable (Boolean) -> Unit = { compact ->
        ArcaneGlassCard(
            accentBorder = true,
            shape = RoundedCornerShape(if (compact) 18.dp else 22.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(if (compact) 12.dp else 14.dp)) {
                OutlinedTextField(
                    value = state.inputUrl,
                    onValueChange = viewModel::setUrl,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Вставьте ссылку (YouTube, VK, сайт...)", color = DuskSlate) },
                    leadingIcon = { Icon(Icons.Rounded.Link, null, tint = AstralCyan) },
                    trailingIcon = {
                        if (state.inputUrl.isNotEmpty()) {
                            IconButton(onClick = { viewModel.setUrl("") }) {
                                Icon(Icons.Rounded.Close, "Очистить", tint = MistLavender)
                            }
                        } else {
                            IconButton(
                                onClick = {
                                    clipboard.getText()?.text?.let { viewModel.setUrl(it) }
                                },
                            ) {
                                Icon(Icons.Rounded.ContentPaste, "Вставить", tint = CelestialGold)
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = VoidObsidian.copy(alpha = 0.55f),
                        unfocusedContainerColor = VoidObsidian.copy(alpha = 0.40f),
                        focusedBorderColor = AstralCyan,
                        unfocusedBorderColor = Color.White.copy(alpha = 0.14f),
                        focusedTextColor = StarlightWhite,
                        unfocusedTextColor = StarlightWhite,
                    ),
                )

                if (state.detectedSource != null) {
                    Spacer(Modifier.height(if (compact) 6.dp else 8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Источник: ${state.detectedSource}",
                            style = MaterialTheme.typography.labelMedium,
                            color = AstralCyan,
                        )
                        if (state.detectedSource == "VK Музыка" && !state.vkConnected) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "• Нужен вход в VK",
                                style = MaterialTheme.typography.labelMedium,
                                color = CelestialGold,
                                modifier = Modifier.clickable(onClick = onOpenSettings),
                            )
                        }
                    }
                }

                Spacer(Modifier.height(if (compact) 8.dp else 10.dp))

                if (compact) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = viewModel::startDownload,
                            enabled = !state.isLoadingPlaylist,
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
                        ) {
                            if (state.isLoadingPlaylist) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    color = StarlightWhite,
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                Icon(Icons.Rounded.Download, null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Скачать аудио", style = MaterialTheme.typography.labelLarge, maxLines = 1)
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                if (state.vkConnected) {
                                    openVkCapture("https://m.vk.ru/audio", -1L)
                                } else {
                                    onOpenSettings()
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = StarlightWhite,
                                containerColor = VoidObsidian.copy(alpha = 0.28f),
                            ),
                        ) {
                            Icon(Icons.Rounded.LibraryMusic, null, tint = CelestialGold, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (state.vkConnected) "Скачать из VK Музыки" else "VK Музыка (нужен вход)",
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                            )
                        }
                    }
                } else {
                    Button(
                        onClick = viewModel::startDownload,
                        enabled = !state.isLoadingPlaylist,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
                    ) {
                        if (state.isLoadingPlaylist) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = StarlightWhite,
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(Icons.Rounded.Download, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Скачать аудио", style = MaterialTheme.typography.labelLarge)
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    OutlinedButton(
                        onClick = {
                            if (state.vkConnected) {
                                openVkCapture("https://m.vk.ru/audio", -1L)
                            } else {
                                onOpenSettings()
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = StarlightWhite,
                            containerColor = VoidObsidian.copy(alpha = 0.28f),
                        ),
                    ) {
                        Icon(Icons.Rounded.LibraryMusic, null, tint = CelestialGold, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (state.vkConnected) "Скачать из VK Музыки" else "Скачать из VK Музыки (нужен вход)",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }

                state.feedbackMessage?.let { msg ->
                    Spacer(Modifier.height(8.dp))
                    Text(msg, style = MaterialTheme.typography.bodySmall, color = EmeraldRune)
                }
            }
        }
    }

    val platformsStripBlock: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf("YouTube", "YouTube Music", "VK Музыка", "SoundCloud", "TikTok", "Rutube", "MP3 / URL")
                .forEach { label ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = 0.035f))
                            .border(0.75.dp, Color.White.copy(alpha = 0.07f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelSmall,
                            color = DuskSlate.copy(alpha = 0.90f),
                        )
                    }
                }
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isLandscape = maxWidth > maxHeight
        if (isLandscape) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
                contentPadding = PaddingValues(top = 6.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item(key = "hdr") { headerBlock() }
                item(key = "input") { inputCardBlock(true) }
                item(key = "chips") { platformsStripBlock() }

                if (failedJobs.isEmpty() && activeJobs.isEmpty()) {
                    item(key = "empty") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            ArcaneSectionTitle(title = "Очередь")
                            Spacer(Modifier.height(6.dp))
                            Text("Очередь пуста", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(2.dp))
                            Text(
                                "Вставь ссылку сверху или нажми «Поделиться» в YouTube, VK или браузере",
                                style = MaterialTheme.typography.bodySmall,
                                color = MistLavender,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                        }
                    }
                } else {
                    if (failedJobs.isNotEmpty()) {
                        item(key = "failed_header") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ArcaneSectionTitle(
                                    title = "Ошибки (${failedJobs.size})",
                                    modifier = Modifier.weight(1f),
                                )
                                if (failedJobs.size > 1) {
                                    TextButton(onClick = viewModel::retryAllFailed) {
                                        Text("Повторить все", color = CelestialGold, style = MaterialTheme.typography.labelMedium)
                                    }
                                    TextButton(onClick = viewModel::dismissAllFailed) {
                                        Text("Убрать", color = DuskSlate, style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                        }
                        items(failedJobs, key = { "err_${it.id}" }) { job ->
                            DownloadJobCard(
                                job = job,
                                onRetry = { viewModel.retry(job) },
                                onOpenInVk = { openVkCapture(job.url, job.id) },
                                onCancel = { viewModel.cancel(job.id) },
                                onDelete = { viewModel.delete(job.id) },
                            )
                        }
                    }
                    item(key = "queue_header") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ArcaneSectionTitle(
                                title = if (activeJobs.isNotEmpty()) "Очередь (${activeJobs.size})" else "Очередь",
                                modifier = Modifier.weight(1f),
                            )
                            if (activeJobs.isNotEmpty()) {
                                TextButton(onClick = viewModel::cancelAll) {
                                    Text("Отменить все", color = CrimsonAlert, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                    if (activeJobs.isEmpty()) {
                        item(key = "queue_empty_note") {
                            Text(
                                text = "Активных загрузок нет",
                                style = MaterialTheme.typography.bodySmall,
                                color = DuskSlate,
                                modifier = Modifier.padding(vertical = 6.dp),
                            )
                        }
                    } else {
                        items(activeJobs, key = { "q_${it.id}" }) { job ->
                            DownloadJobCard(
                                job = job,
                                onRetry = { viewModel.retry(job) },
                                onOpenInVk = { openVkCapture(job.url, job.id) },
                                onCancel = { viewModel.cancel(job.id) },
                                onDelete = { viewModel.delete(job.id) },
                            )
                        }
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
            ) {
                Spacer(Modifier.height(10.dp))
                headerBlock()
                Spacer(Modifier.height(12.dp))
                inputCardBlock(false)
                Spacer(Modifier.height(12.dp))
                platformsStripBlock()
                Spacer(Modifier.height(14.dp))

                if (failedJobs.isEmpty() && activeJobs.isEmpty()) {
                    ArcaneSectionTitle(title = "Очередь")
                    Spacer(Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(bottom = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(CircleShape)
                                    .background(AstralCyan.copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Rounded.Download, null, tint = AstralCyan, modifier = Modifier.size(30.dp))
                            }
                            Spacer(Modifier.height(10.dp))
                            Text("Очередь пуста", style = MaterialTheme.typography.titleLarge)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Вставь ссылку сверху или нажми «Поделиться» в YouTube, VK или браузере",
                                style = MaterialTheme.typography.bodySmall,
                                color = MistLavender,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 16.dp),
                    ) {
                        if (failedJobs.isNotEmpty()) {
                            item(key = "failed_header") {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    ArcaneSectionTitle(
                                        title = "Ошибки (${failedJobs.size})",
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (failedJobs.size > 1) {
                                        TextButton(onClick = viewModel::retryAllFailed) {
                                            Text("Повторить все", color = CelestialGold, style = MaterialTheme.typography.labelMedium)
                                        }
                                        TextButton(onClick = viewModel::dismissAllFailed) {
                                            Text("Убрать", color = DuskSlate, style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                }
                            }
                            items(failedJobs, key = { "err_${it.id}" }) { job ->
                                DownloadJobCard(
                                    job = job,
                                    onRetry = { viewModel.retry(job) },
                                    onOpenInVk = { openVkCapture(job.url, job.id) },
                                    onCancel = { viewModel.cancel(job.id) },
                                    onDelete = { viewModel.delete(job.id) },
                                )
                            }
                            item(key = "queue_spacer") {
                                Spacer(Modifier.height(4.dp))
                            }
                        }

                        item(key = "queue_header") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ArcaneSectionTitle(
                                    title = if (activeJobs.isNotEmpty()) "Очередь (${activeJobs.size})" else "Очередь",
                                    modifier = Modifier.weight(1f),
                                )
                                if (activeJobs.isNotEmpty()) {
                                    TextButton(onClick = viewModel::cancelAll) {
                                        Text("Отменить все", color = CrimsonAlert, style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                        }

                        if (activeJobs.isEmpty()) {
                            item(key = "queue_empty_note") {
                                Text(
                                    text = "Активных загрузок нет",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = DuskSlate,
                                    modifier = Modifier.padding(vertical = 8.dp),
                                )
                            }
                        } else {
                            items(activeJobs, key = { "q_${it.id}" }) { job ->
                                DownloadJobCard(
                                    job = job,
                                    onRetry = { viewModel.retry(job) },
                                    onOpenInVk = { openVkCapture(job.url, job.id) },
                                    onCancel = { viewModel.cancel(job.id) },
                                    onDelete = { viewModel.delete(job.id) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    state.playlistItems?.let { items ->
        PlaylistSelectionDialog(
            initialTitle = state.playlistTitle,
            items = items,
            onDismiss = viewModel::dismissPlaylistPreview,
            onConfirm = { picked, createPl, plName ->
                viewModel.downloadSelectedPlaylistItems(picked, createPl, plName)
            },
        )
    }
}

@Composable
private fun DownloadJobCard(
    job: DownloadJobEntity,
    onRetry: () -> Unit,
    onOpenInVk: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
) {
    val isRunning = job.status == DownloadJobEntity.STATUS_RUNNING || job.status == DownloadJobEntity.STATUS_QUEUED
    val isDone = job.status == DownloadJobEntity.STATUS_COMPLETED
    val isFailed = job.status == DownloadJobEntity.STATUS_FAILED || job.status == DownloadJobEntity.STATUS_CANCELLED

    ArcaneGlassCard(
        shape = RoundedCornerShape(16.dp),
        accentBorder = isRunning,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TrackCoverArt(
                    coverUri = job.coverUrl,
                    contentDescription = null,
                    modifier = Modifier.size(46.dp),
                    shape = RoundedCornerShape(12.dp),
                    iconSize = 20.dp,
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = job.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = StarlightWhite,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${job.sourceLabel} • ${job.format.uppercase()}${if (job.artist.isNotBlank()) " • ${job.artist}" else ""}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MistLavender,
                        maxLines = 1,
                    )
                }
                when {
                    isRunning -> IconButton(onClick = onCancel, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Rounded.Close, "Отменить", tint = MistLavender)
                    }
                    isDone -> {
                        Icon(Icons.Rounded.CheckCircle, null, tint = EmeraldRune, modifier = Modifier.size(22.dp))
                        IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Rounded.Close, "Убрать", tint = DuskSlate, modifier = Modifier.size(18.dp))
                        }
                    }
                    isFailed -> {
                        // Decision buttons rendered prominently below error message
                    }
                }
            }

            if (isRunning) {
                Spacer(Modifier.height(8.dp))
                if (job.progress < 0.05f) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = AstralCyan,
                        trackColor = Color.White.copy(alpha = 0.08f),
                    )
                } else {
                    LinearProgressIndicator(
                        progress = { job.progress.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = AstralCyan,
                        trackColor = Color.White.copy(alpha = 0.08f),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = job.statusMessage.ifBlank { "Обработка..." },
                    style = MaterialTheme.typography.labelSmall,
                    color = AstralCyan,
                    maxLines = 1,
                )
            } else if (isFailed) {
                if (!job.errorMessage.isNullOrBlank()) {
                    var showDetails by remember(job.id, job.errorMessage) { mutableStateOf(false) }
                    val (friendlySummary, hasExtraDetails) = remember(job.errorMessage) {
                        summarizeDownloadError(job.errorMessage)
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.ErrorOutline, null, tint = CrimsonAlert, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = friendlySummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = CrimsonAlert,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (hasExtraDetails) {
                        Text(
                            text = if (showDetails) "Скрыть ▴" else "Подробнее ▾",
                            style = MaterialTheme.typography.labelSmall,
                            color = DuskSlate,
                            modifier = Modifier
                                .padding(start = 21.dp, top = 2.dp)
                                .clickable { showDetails = !showDetails },
                        )
                        if (showDetails) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = job.errorMessage,
                                style = MaterialTheme.typography.labelSmall,
                                color = MistLavender.copy(alpha = 0.78f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(VoidObsidian.copy(alpha = 0.55f))
                                    .padding(8.dp),
                            )
                        }
                    }
                }
                val isVkTrack = job.url.lowercase().let { it.contains("vk.ru/") || it.contains("vk.com/") }
                Spacer(Modifier.height(8.dp))
                if (isVkTrack) {
                    Button(
                        onClick = onOpenInVk,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(36.dp),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst.copy(alpha = 0.85f)),
                    ) {
                        Icon(Icons.Rounded.LibraryMusic, null, tint = StarlightWhite, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Открыть в VK и перехватить", color = StarlightWhite, style = MaterialTheme.typography.labelMedium)
                    }
                    Spacer(Modifier.height(6.dp))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onRetry,
                        modifier = Modifier
                            .weight(1f)
                            .height(36.dp),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CelestialGold.copy(alpha = 0.22f)),
                    ) {
                        Icon(Icons.Rounded.Refresh, null, tint = CelestialGold, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Повторить", color = CelestialGold, style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = onDelete,
                        modifier = Modifier
                            .weight(1f)
                            .height(36.dp),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    ) {
                        Icon(Icons.Rounded.Close, null, tint = MistLavender, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Отменить", color = MistLavender, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

private fun summarizeDownloadError(raw: String): Pair<String, Boolean> {
    val lower = raw.lowercase()
    val short = when {
        lower.contains("remixsid") || lower.contains("войдите в аккаунт vk") || lower.contains("повторный вход") ->
            "Нужна авторизация в VK (Настройки → VK Музыка)"
        lower.contains("bad_hash") || lower.contains("owner=nolist") ->
            "VK скрыл одиночную ссылку — нажмите «Открыть в VK» и запустите трек"
        lower.contains("vk не отдал поток") || lower.contains("rawurl=empty") ->
            "VK не отдал аудиопоток — проверьте вход или повторите позже"
        lower.contains("не робот") || lower.contains("not a bot") || lower.contains("login_required") ->
            "YouTube запросил проверку «не робот» — смените VPN"
        lower.contains("возрастным ограничением") || lower.contains("confirm your age") ->
            "Видео с возрастным ограничением (требуется вход)"
        lower.contains("недоступно") || lower.contains("unavailable") || lower.contains("private") ->
            "Трек или видео недоступны / скрыты"
        lower.contains("timed out") || lower.contains("нет ответа") || lower.contains("resolve host") ->
            "Нет ответа от сайта — проверьте интернет или VPN"
        raw.length > 88 || raw.contains("{") || raw.contains("uid=") || raw.contains("http") ->
            "Не удалось скачать — нажмите «Подробнее»"
        else -> return raw to false
    }
    return short to (short != raw)
}

@Composable
private fun PlaylistSelectionDialog(
    initialTitle: String,
    items: List<PlaylistPreviewItem>,
    onDismiss: () -> Unit,
    onConfirm: (List<PlaylistPreviewItem>, createLocalPlaylist: Boolean, playlistName: String) -> Unit,
) {
    val selected = remember(items) {
        mutableStateListOf<Boolean>().apply { repeat(items.size) { add(true) } }
    }
    var createLocalPlaylist by remember(initialTitle) { androidx.compose.runtime.mutableStateOf(true) }
    var playlistName by remember(initialTitle) { androidx.compose.runtime.mutableStateOf(initialTitle) }
    val selectedCount = selected.count { it }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MidnightIndigo,
        title = {
            Column {
                Text(initialTitle, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${items.size} треков • выбрано: $selectedCount", style = MaterialTheme.typography.bodySmall, color = MistLavender)
            }
        },
        text = {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { for (i in selected.indices) selected[i] = true }) {
                        Text("Все", color = AstralCyan)
                    }
                    TextButton(onClick = { for (i in selected.indices) selected[i] = false }) {
                        Text("Снять все", color = MistLavender)
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { createLocalPlaylist = !createLocalPlaylist },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = createLocalPlaylist,
                        onCheckedChange = { createLocalPlaylist = it },
                        colors = CheckboxDefaults.colors(checkedColor = CelestialGold),
                    )
                    Text("Создать плейлист в Медиатеке", style = MaterialTheme.typography.bodySmall, color = StarlightWhite)
                }
                if (createLocalPlaylist) {
                    OutlinedTextField(
                        value = playlistName,
                        onValueChange = { playlistName = it },
                        label = { Text("Название плейлиста") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                    )
                }
                LazyColumn(modifier = Modifier.height(260.dp)) {
                    items(items.size) { idx ->
                        val item = items[idx]
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selected[idx] = !selected[idx] }
                                .padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = selected[idx],
                                onCheckedChange = { selected[idx] = it },
                                colors = CheckboxDefaults.colors(checkedColor = ArcaneAmethyst),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.title, color = StarlightWhite, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (item.uploader.isNotBlank()) {
                                    Text(item.uploader, style = MaterialTheme.typography.bodySmall, color = MistLavender, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val picked = items.filterIndexed { i, _ -> selected.getOrElse(i) { false } }
                    onConfirm(picked, createLocalPlaylist, playlistName)
                },
                enabled = selectedCount > 0,
                colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
            ) {
                Text("Скачать ($selectedCount)")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}
