package com.nihil.music.feature.settings

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Login
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.MergeType
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nihil.music.core.settings.AppTheme
import com.nihil.music.core.settings.AudioOutputFormat
import com.nihil.music.core.settings.AudioQuality
import com.nihil.music.core.theme.ArcaneAmethyst
import com.nihil.music.core.theme.ArcaneAmethystGlow
import com.nihil.music.core.theme.ArcaneGlassCard
import com.nihil.music.core.theme.ArcaneSectionTitle
import com.nihil.music.core.theme.ArcaneSurface
import com.nihil.music.core.theme.AstralCyan
import com.nihil.music.core.theme.CelestialGold
import com.nihil.music.core.theme.CrimsonAlert
import com.nihil.music.core.theme.EmeraldRune
import com.nihil.music.core.theme.MidnightIndigo
import com.nihil.music.core.theme.MistLavender
import com.nihil.music.core.theme.NihilPalette
import com.nihil.music.core.theme.PrimaryPalette
import com.nihil.music.core.theme.StarlightWhite
import kotlin.math.PI
import kotlin.math.sin
import com.nihil.music.feature.downloader.VkLoginActivity
import com.nihil.music.feature.library.LibraryRepository

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showAboutDialog by remember { mutableStateOf(false) }
    var showMergeArtistsDialog by remember { mutableStateOf(false) }

    val vkLoginLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val cookies = result.data?.getStringExtra(VkLoginActivity.EXTRA_COOKIES)
            if (!cookies.isNullOrBlank()) {
                viewModel.saveVkCookies(cookies)
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()?.let { viewModel.importJsonBackup(it) }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 10.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column {
                Text(
                    text = "Настройки",
                    style = MaterialTheme.typography.displayLarge,
                    color = StarlightWhite,
                )
                Text(
                    text = "Конфигурация плеера, портала загрузок и хроник",
                    style = MaterialTheme.typography.bodySmall,
                    color = MistLavender,
                )
            }
        }

        state.statusMessage?.let { msg ->
            item {
                ArcaneGlassCard(accentBorder = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodyMedium,
                        color = AstralCyan,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }

        // Theme selector card
        item {
            ArcaneSectionTitle(title = "Оформление")
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AppTheme.entries.forEach { theme ->
                    ThemePreviewCard(
                        theme = theme,
                        selected = state.prefs.appTheme == theme,
                        onClick = { viewModel.setAppTheme(theme) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // Format & quality card
        item {
            ArcaneSectionTitle(title = "Аудио загрузки")
            Spacer(Modifier.height(6.dp))
            ArcaneGlassCard(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Формат файла", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AudioOutputFormat.entries.forEach { fmt ->
                            FilterChip(
                                selected = state.prefs.audioFormat == fmt,
                                onClick = { viewModel.setFormat(fmt) },
                                label = { Text(fmt.extension.uppercase()) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = ArcaneAmethyst,
                                    selectedLabelColor = StarlightWhite,
                                    containerColor = ArcaneSurface,
                                ),
                            )
                        }
                    }

                    Text("Качество звука", style = MaterialTheme.typography.titleMedium)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AudioQuality.entries.forEach { qual ->
                                FilterChip(
                                    selected = state.prefs.audioQuality == qual,
                                    onClick = { viewModel.setQuality(qual) },
                                    label = {
                                        Text(
                                            when (qual) {
                                                AudioQuality.BEST -> "Макс"
                                                AudioQuality.HIGH -> "192k"
                                                AudioQuality.MEDIUM -> "128k"
                                            },
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = ArcaneAmethyst,
                                        selectedLabelColor = StarlightWhite,
                                        containerColor = ArcaneSurface,
                                    ),
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Встраивать обложку и теги", style = MaterialTheme.typography.titleMedium)
                            Text("Название, исполнитель и картинка прямо в файл", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(
                            checked = state.prefs.embedCoverAndTags,
                            onCheckedChange = viewModel::setEmbedTags,
                            colors = SwitchDefaults.colors(checkedTrackColor = ArcaneAmethyst),
                        )
                    }
                }
            }
        }

        // yt-dlp engine card
        item {
            ArcaneSectionTitle(title = "Движок загрузок")
            Spacer(Modifier.height(6.dp))
            ArcaneGlassCard(accentBorder = true, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Download, null, tint = AstralCyan)
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("yt-dlp + ffmpeg", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Версия: ${state.prefs.ytDlpVersion}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MistLavender,
                            )
                        }
                    }
                    Text(
                        "Если YouTube изменит алгоритмы и загрузка перестанет работать — обнови движок одной кнопкой без переустановки APK.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MistLavender,
                    )
                    Button(
                        onClick = viewModel::updateYtDlp,
                        enabled = !state.isUpdatingEngine,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
                    ) {
                        if (state.isUpdatingEngine) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), color = StarlightWhite, strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Обновление...")
                        } else {
                            Icon(Icons.Rounded.SystemUpdateAlt, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Обновить yt-dlp")
                        }
                    }
                }
            }
        }

        // VK Music card
        item {
            ArcaneSectionTitle(title = "VK Музыка")
            Spacer(Modifier.height(6.dp))
            ArcaneGlassCard(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (state.prefs.vkConnected) Icons.Rounded.CloudDone else Icons.Rounded.Login,
                            null,
                            tint = if (state.prefs.vkConnected) EmeraldRune else CelestialGold,
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                if (state.prefs.vkConnected) {
                                    "VK подключён" + if (state.prefs.vkUserName.isNotBlank()) " • ${state.prefs.vkUserName}" else ""
                                } else {
                                    "Требуется вход для VK Музыки"
                                },
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                "Cookies хранятся только на этом телефоне (шифрование Android Keystore + Tink)",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { vkLoginLauncher.launch(Intent(context, VkLoginActivity::class.java)) },
                            colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Login, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (state.prefs.vkConnected) "Обновить вход" else "Войти в VK")
                        }
                        if (state.prefs.vkConnected) {
                            OutlinedButton(onClick = viewModel::disconnectVk) {
                                Icon(Icons.Rounded.Logout, null, tint = CrimsonAlert, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Выйти", color = CrimsonAlert)
                            }
                        }
                    }
                }
            }
        }

        // Atmosphere card
        item {
            ArcaneSectionTitle(title = "Атмосфера")
            Spacer(Modifier.height(6.dp))
            ArcaneGlassCard(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.AutoAwesome, null, tint = CelestialGold)
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        val isPrimaryTheme = state.prefs.appTheme == AppTheme.PRIMARY
                        Text(
                            if (isPrimaryTheme) "Жидкие волны на фоне" else "Звёздная пыль на фоне",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            if (isPrimaryTheme) "Плавное переливание фиолетовых волн" else "Плавная анимация частиц и туманностей",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(
                        checked = state.prefs.showStarsBackground,
                        onCheckedChange = viewModel::setShowStars,
                        colors = SwitchDefaults.colors(checkedTrackColor = ArcaneAmethyst),
                    )
                }
            }
        }

        // Library maintenance card
        item {
            ArcaneSectionTitle(title = "Медиатека")
            Spacer(Modifier.height(6.dp))
            ArcaneGlassCard(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.CleaningServices, null, tint = AstralCyan)
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Удаление копий", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Проверяет все треки (по файлу, названию и исполнителю) и оставляет только лучшую копию, сохраняя плейлисты, избранное и статистику",
                                style = MaterialTheme.typography.bodySmall,
                                color = MistLavender,
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = viewModel::removeDuplicates,
                        enabled = !state.isCleaningDuplicates,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (state.isCleaningDuplicates) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), color = AstralCyan, strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Проверка треков...")
                        } else {
                            Icon(Icons.Rounded.CleaningServices, null, tint = AstralCyan, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Удалить копии")
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            viewModel.loadArtistsForMerge()
                            showMergeArtistsDialog = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.MergeType, null, tint = CelestialGold, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Объединить авторов")
                    }
                }
            }
        }

        // Backup & Export card
        item {
            ArcaneSectionTitle(title = "Резервные копии и экспорт")
            Spacer(Modifier.height(6.dp))
            ArcaneGlassCard(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { viewModel.exportJsonBackup { context.startActivity(it) } },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.FileUpload, null, modifier = Modifier.size(18.dp), tint = ArcaneAmethystGlow)
                            Spacer(Modifier.width(6.dp))
                            Text("JSON бэкап")
                        }
                        OutlinedButton(
                            onClick = { viewModel.exportCsvStats { context.startActivity(it) } },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.FileDownload, null, modifier = Modifier.size(18.dp), tint = AstralCyan)
                            Spacer(Modifier.width(6.dp))
                            Text("CSV отчёт")
                        }
                    }
                    OutlinedButton(
                        onClick = { importLauncher.launch(arrayOf("application/json", "*/*")) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Восстановить историю из JSON")
                    }
                }
            }
        }

        // About card
        item {
            ArcaneSectionTitle(title = "Информация")
            Spacer(Modifier.height(6.dp))
            ArcaneGlassCard(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Info, null, tint = CelestialGold)
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("О приложении", style = MaterialTheme.typography.titleMedium)
                        Text("Nihil Music • все возможности", style = MaterialTheme.typography.bodySmall, color = MistLavender)
                    }
                    OutlinedButton(onClick = { showAboutDialog = true }) {
                        Text("Открыть")
                    }
                }
            }
        }
    }

    if (showMergeArtistsDialog) {
        MergeArtistsDialog(
            artists = state.availableArtists,
            onDismiss = { showMergeArtistsDialog = false },
            onMerge = { sources, target ->
                viewModel.mergeArtists(sources, target)
                showMergeArtistsDialog = false
            },
        )
    }

    if (showAboutDialog) {
        AboutAppDialog(onDismiss = { showAboutDialog = false })
    }
}

@Composable
private fun MergeArtistsDialog(
    artists: List<LibraryRepository.ArtistGroupInfo>,
    onDismiss: () -> Unit,
    onMerge: (Set<String>, String) -> Unit,
) {
    val selected = remember(artists) { androidx.compose.runtime.mutableStateMapOf<String, Boolean>() }
    var targetName by remember(artists) { mutableStateOf("") }
    val selectedNames = selected.filterValues { it }.keys

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MidnightIndigo,
        title = { Text("Объединить авторов", style = MaterialTheme.typography.titleLarge) },
        text = {
            if (artists.size < 2) {
                Text("В медиатеке пока недостаточно авторов для объединения.", color = MistLavender)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Выберите два или более имени (например, «Арктида» и «АрктидА») и укажите итоговое название:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MistLavender,
                    )
                    OutlinedTextField(
                        value = targetName,
                        onValueChange = { targetName = it },
                        label = { Text("Итоговое имя автора") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    LazyColumn(modifier = Modifier.height(260.dp)) {
                        items(artists.size) { idx ->
                            val item = artists[idx]
                            val checked = selected[item.name] == true
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val next = !checked
                                        selected[item.name] = next
                                        if (next && targetName.isBlank()) {
                                            targetName = item.name
                                        }
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { isChecked ->
                                        selected[item.name] = isChecked
                                        if (isChecked && targetName.isBlank()) {
                                            targetName = item.name
                                        }
                                    },
                                    colors = CheckboxDefaults.colors(checkedColor = ArcaneAmethyst),
                                )
                                Text(
                                    text = item.name,
                                    color = StarlightWhite,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "${item.trackCount}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MistLavender,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (artists.size >= 2) {
                Button(
                    onClick = { onMerge(selectedNames, targetName) },
                    enabled = selectedNames.size >= 2 && targetName.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
                ) {
                    Text("Объединить")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        },
    )
}

@Composable
private fun AboutAppDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MidnightIndigo,
        title = {
            Column {
                Text("Nihil Music", style = MaterialTheme.typography.headlineMedium, color = CelestialGold)
                Text("Локальный плеер, загрузчик и хроники прослушивания", style = MaterialTheme.typography.bodySmall, color = MistLavender)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .height(420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AboutSection(
                    title = "Плеер и звук",
                    body = "• Фоновое воспроизведение, очередь с изменением порядка, скорость 0.5x–2.0x, таймер сна.\n" +
                        "• Повтор трека / всего списка и обычное перемешивание.\n" +
                        "• Аппаратный 5-полосный эквалайзер + усиление баса с 8 пресетами и автосохранением.\n" +
                        "• Живая аудиовизуализация (FFT-эквалайзер), реагирующая на ритм и частоты музыки.\n" +
                        "• Системный контроллер мультимедиа, шторка, Bluetooth-гарнитуры и Android Auto.",
                )
                AboutSection(
                    title = "Медиатека и плейлисты",
                    body = "• Автосканирование музыки телефона и автоудаление записей, чьи файлы были удалены.\n" +
                        "• Плейлисты с родными обложками VK или автоматическим коллажем 2×2 из треков.\n" +
                        "• Импорт любых папок телефона как отдельных плейлистов.\n" +
                        "• Защита от случайного удаления плейлиста (удаление спрятано внутрь с подтверждением).\n" +
                        "• Умное перемешивание «По прослушиваниям», редактирование тегов и свои обложки к трекам.\n" +
                        "• Кнопка «Удалить копии» в Настройках — склеивает дубли, сохраняя избранное, обложки, плейлисты и статистику.",
                )
                AboutSection(
                    title = "Загрузки по ссылкам",
                    body = "• Работает прямо на устройстве (yt-dlp + ffmpeg) без сторонних серверов.\n" +
                        "• Поддержка YouTube, YouTube Music, VK Музыки (одиночные треки и целые плейлисты с обложками), SoundCloud, TikTok, Rutube и прямых ссылок.\n" +
                        "• Кнопка «Поделиться» из других приложений сразу открывает экран «Загрузки».\n" +
                        "• Удобное разделение: ошибки наверху (Повторить / Отменить / Повторить все), очередь ниже с кнопкой «Отменить все».\n" +
                        "• Обновление движка yt-dlp одной кнопкой без переустановки APK.",
                )
                AboutSection(
                    title = "Хроники (статистика)",
                    body = "• Статистика за день, неделю, месяц и всё время: время прослушивания, число запусков, уникальные треки и серии дней.\n" +
                        "• Топ треков (сначала по числу прослушиваний, затем по времени) и топ исполнителей.\n" +
                        "• Экспорт/импорт резервной копии в JSON и отчётов в CSV.",
                )
                AboutSection(
                    title = "Конфиденциальность и EMUI",
                    body = "• Вся музыка, история и настройки хранятся только на вашем телефоне.\n" +
                        "• Сессия VK (cookies) шифруется через Android Keystore + Google Tink.\n" +
                        "• Совет для Huawei EMUI 15: разрешите уведомления и ручной запуск в батарее — карточка Nihil Music появляется в «Контроллере мультимедиа» во время воспроизведения.",
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
            ) {
                Text("Понятно")
            }
        },
    )
}

@Composable
private fun AboutSection(title: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = AstralCyan)
        Text(body, style = MaterialTheme.typography.bodySmall, color = StarlightWhite.copy(alpha = 0.9f))
    }
}

@Composable
private fun ThemePreviewCard(
    theme: AppTheme,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pal = if (theme == AppTheme.PRIMARY) PrimaryPalette else NihilPalette
    val borderBrush = if (selected) {
        Brush.linearGradient(listOf(pal.primaryGlow, pal.secondary))
    } else {
        Brush.linearGradient(listOf(Color.White.copy(alpha = 0.10f), Color.White.copy(alpha = 0.04f)))
    }
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        color = pal.surface,
        border = BorderStroke(if (selected) 2.dp else 1.dp, borderBrush),
        tonalElevation = 0.dp,
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Brush.verticalGradient(listOf(pal.voidObsidian, pal.midnightIndigo, pal.voidObsidian))),
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(pal.primary.copy(alpha = 0.45f), Color.Transparent),
                            center = Offset(w * 0.28f, h * 0.25f),
                            radius = w * 0.72f,
                        ),
                        radius = w * 0.72f,
                        center = Offset(w * 0.28f, h * 0.25f),
                    )
                    if (theme == AppTheme.PRIMARY) {
                        // Miniature liquid purple wave preview
                        val p1 = Path().apply {
                            moveTo(0f, h * 0.62f)
                            for (i in 0..16) {
                                val t = i / 16f
                                lineTo(t * w, h * 0.58f + sin(t * 2f * PI.toFloat() * 1.4f) * h * 0.12f)
                            }
                            lineTo(w, h)
                            lineTo(0f, h)
                            close()
                        }
                        drawPath(p1, color = pal.primaryDeep.copy(alpha = 0.75f))
                        val p2 = Path().apply {
                            moveTo(0f, h * 0.76f)
                            for (i in 0..16) {
                                val t = i / 16f
                                lineTo(t * w, h * 0.74f + sin(t * 2f * PI.toFloat() * 1.8f + 1.4f) * h * 0.10f)
                            }
                            lineTo(w, h)
                            lineTo(0f, h)
                            close()
                        }
                        drawPath(p2, color = pal.primary.copy(alpha = 0.55f))
                        drawPath(
                            p2,
                            color = pal.secondary.copy(alpha = 0.70f),
                            style = Stroke(width = 1.4.dp.toPx()),
                        )
                    } else {
                        // Miniature starlight & radial glow preview
                        val dots = listOf(
                            Offset(w * 0.20f, h * 0.34f) to 1.8.dp.toPx(),
                            Offset(w * 0.72f, h * 0.28f) to 1.4.dp.toPx(),
                            Offset(w * 0.84f, h * 0.66f) to 1.6.dp.toPx(),
                            Offset(w * 0.42f, h * 0.74f) to 1.2.dp.toPx(),
                            Offset(w * 0.58f, h * 0.48f) to 2.0.dp.toPx(),
                        )
                        dots.forEach { (pt, r) ->
                            drawCircle(color = pal.secondarySoft.copy(alpha = 0.65f), radius = r, center = pt)
                        }
                        drawCircle(
                            color = pal.tertiary.copy(alpha = 0.80f),
                            radius = 10.dp.toPx(),
                            center = Offset(w * 0.50f, h * 0.50f),
                            style = Stroke(width = 1.4.dp.toPx()),
                        )
                    }
                }
                if (selected) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = pal.secondary,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .size(18.dp),
                    )
                }
            }
            Column {
                Text(
                    text = theme.label,
                    style = MaterialTheme.typography.titleMedium,
                    color = pal.starlightWhite,
                )
                Text(
                    text = theme.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = pal.mistLavender,
                    maxLines = 1,
                )
            }
        }
    }
}
