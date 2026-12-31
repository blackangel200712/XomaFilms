package com.example.myfistapp

import android.content.Context
import android.os.Bundle
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import androidx.compose.runtime.remember
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import com.example.myfistapp.ui.theme.MyFistAppTheme

class MainActivity : ComponentActivity() {
    private val viewModel: MoviesViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MyFistAppTheme {
                var showSettings by rememberSaveable { mutableStateOf(false) }
                // Редактируемый ресурс: null — экран не открыт, "" — добавление нового, иначе id существующего
                var editProfileId by rememberSaveable { mutableStateOf<String?>(null) }
                var playingMovie by remember { mutableStateOf<Movie?>(null) }
                // Последний запущенный фильм: после выхода из плеера список возвращается к нему и подсвечивает его
                var lastPlayed by remember { mutableStateOf<Movie?>(null) }

                // Разрешение локальной сети (Android 17+). Сканируем независимо от ответа:
                // на старых версиях Android оно не требуется.
                val permissionGranted = androidx.core.content.ContextCompat.checkSelfPermission(
                    this@MainActivity, "android.permission.ACCESS_LOCAL_NETWORK"
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                val permissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) { granted -> if (granted && !permissionGranted) viewModel.scan() }

                // Сканирование стартует при выборе ресурса, не дожидаясь ответа на запрос разрешения;
                // если разрешение выдали только сейчас — сканируем ещё раз.
                LaunchedEffect(Unit) {
                    if (!permissionGranted) permissionLauncher.launch("android.permission.ACCESS_LOCAL_NETWORK")
                }

                val movie = playingMovie
                val editId = editProfileId
                if (movie != null) {
                    // На время просмотра останавливаем фоновое сканирование: оно отнимает процессор,
                    // сеть и память (GC-паузы), из-за чего программное декодирование видео не успевает.
                    DisposableEffect(Unit) {
                        viewModel.pauseScan()
                        onDispose { viewModel.resumeScan() }
                    }
                    PlayerScreen(
                        movie = movie,
                        settings = viewModel.settings,
                        posterUrl = viewModel.posters[movie.url],
                        onClose = { playingMovie = null }
                    )
                } else if (editId != null) {
                    BackHandler { editProfileId = null }
                    ProfileEditScreen(
                        initial = viewModel.profiles.firstOrNull { it.id == editId },
                        onBack = { editProfileId = null },
                        onSave = {
                            viewModel.saveProfile(it)
                            editProfileId = null
                            showSettings = false
                        }
                    )
                } else if (showSettings) {
                    // Настройки открываются и из списка фильмов, и с экрана выбора ресурса (когда ресурс ещё не выбран)
                    BackHandler { showSettings = false }
                    SettingsScreen(
                        initial = viewModel.settings,
                        resourceName = viewModel.activeProfile?.name.orEmpty(),
                        resourcePath = viewModel.activeProfile?.path.orEmpty(),
                        onBack = { showSettings = false },
                        onSave = {
                            viewModel.saveSettings(it)
                            showSettings = false
                        },
                        onOverlayChange = viewModel::setShowOverlay,
                        profiles = viewModel.profiles,
                        onClearProfileCache = viewModel::clearProfileCache,
                        onEditResource = { editProfileId = viewModel.activeProfileId },
                        onSwitchResource = {
                            showSettings = false
                            lastPlayed = null
                            viewModel.closeProfile()
                        }
                    )
                } else if (viewModel.activeProfileId == null) {
                    // Начало сеанса: выбираем, с каким сетевым ресурсом работать
                    ProfilePickerScreen(
                        profiles = viewModel.profiles,
                        onSelect = viewModel::selectProfile,
                        onAdd = { editProfileId = "" },
                        onEdit = { editProfileId = it },
                        onDelete = viewModel::deleteProfile,
                        onOpenSettings = { showSettings = true },
                        onExit = { finish() }
                    )
                } else {
                    MoviesScreen(
                        settings = viewModel.settings,
                        state = viewModel.scanState,
                        posters = viewModel.posters,
                        ratings = viewModel.ratings,
                        videoMeta = viewModel.videoMeta,
                        scanGeneration = viewModel.scanGeneration,
                        scanProgress = viewModel.scanProgress,
                        initialDir = lastPlayed?.relativePath?.substringBeforeLast('/', "") ?: viewModel.lastDir,
                        initialKey = lastPlayed?.let { m ->
                            viewModel.positionFor(m.relativePath.substringBeforeLast('/', ""))?.first ?: m.relativePath
                        } ?: viewModel.lastKey,
                        initialOffset = lastPlayed?.let { m ->
                            viewModel.positionFor(m.relativePath.substringBeforeLast('/', ""))?.second ?: 0
                        } ?: viewModel.lastOffset,
                        initialFocusKey = lastPlayed?.relativePath,
                        positionFor = viewModel::positionFor,
                        onPosition = viewModel::savePosition,
                        onRequestDetails = viewModel::requestDetails,
                        onRescan = viewModel::scan,
                        onPrioritize = viewModel::prioritizeFolder,
                        onOpenSettings = { showSettings = true },
                        onPlay = { lastPlayed = it; playingMovie = it },
                        onExit = { lastPlayed = null; viewModel.closeProfile() }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoviesScreen(
    settings: ShareSettings,
    state: ScanState,
    posters: Map<String, String>,
    ratings: Map<String, Double>,
    videoMeta: Map<String, VideoMeta>,
    scanGeneration: Int,
    scanProgress: String = "",
    initialDir: String,
    initialKey: String?,
    initialOffset: Int,
    initialFocusKey: String? = null,
    positionFor: (String) -> Pair<String?, Int>?,
    onPosition: (String, String?, Int) -> Unit,
    onRequestDetails: (Movie) -> Unit,
    onRescan: () -> Unit,
    onOpenSettings: () -> Unit,
    onPlay: (Movie) -> Unit,
    onExit: () -> Unit,
    onPrioritize: (String) -> Unit = {}
) {
    // Текущая папка внутри сетевой папки ("" — корень), например "Американка (American Woman)/Сезон 1".
    // Начинаем с последней открытой папки и строки, на которой остановились.
    var currentDir by rememberSaveable { mutableStateOf(initialDir) }
    // Вошли в папку — сканер читает её в первую очередь, не дожидаясь своей очереди
    LaunchedEffect(currentDir) { onPrioritize(currentDir) }
    var pendingKey by remember { mutableStateOf(initialKey) }
    var pendingOffset by remember { mutableStateOf(initialOffset) }
    // Строка, на которую после возврата в список ставится курсор: запущенный фильм или папка, из которой вышли.
    // Логика одна для обоих случаев: восстанавливаем сохранённую прокрутку и отдаём строке фокус.
    var pendingFocus by remember { mutableStateOf(initialFocusKey) }
    // Выход из папки: возвращаемся в родительском списке на то место, где были до входа,
    // а курсор ставим на папку, из которой вышли
    fun goUp() {
        val parent = currentDir.substringBeforeLast('/', "")
        val saved = positionFor(parent)
        if (saved?.first != null) {
            pendingKey = saved.first
            pendingOffset = saved.second
        } else {
            pendingKey = "dir:$currentDir"
            pendingOffset = 0
        }
        pendingFocus = "dir:$currentDir"
        currentDir = parent
    }
    BackHandler(enabled = currentDir.isNotEmpty()) { goUp() }
    // Из корня ресурса «Назад» возвращает к списку ресурсов
    BackHandler(enabled = currentDir.isEmpty()) { onExit() }

    val backAction: (() -> Unit)? = if (currentDir.isEmpty()) null else ({ goUp() })
    val showList = settings.path.isNotBlank() && state is ScanState.Done &&
        !(state.movies.isEmpty() && state.folders.isEmpty() && !state.scanning)

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            // На экране списка отдельной шапки нет: кнопки и строка состояния объединены в одну строку над списком.
            // Для остальных состояний (загрузка, ошибка, пустая папка) показываем компактную панель.
            if (!showList) {
                CompactTopBar(
                    title = if (currentDir.isEmpty()) "" else currentDir.substringAfterLast('/'),
                    onBack = backAction,
                    onRescan = onRescan,
                    rescanEnabled = settings.path.isNotBlank(),
                    onOpenSettings = onOpenSettings
                )
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            when {
                settings.path.isBlank() -> Message("Укажите сетевую папку в настройках (значок шестерёнки)")
                state is ScanState.Loading -> Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.padding(24.dp)
                ) {
                    CircularProgressIndicator()
                    Text(text = state.message, textAlign = TextAlign.Center)
                }
                state is ScanState.Error -> Message(
                    "Не удалось прочитать папку:\n${state.message}" + authHint(state.message) +
                        "\n\nСетевая папка недоступна — фильмы могут быть недоступны."
                )
                state is ScanState.Done && state.movies.isEmpty() && state.folders.isEmpty() && !state.scanning -> Message(
                    "Фильмы в папке не найдены" +
                        if (state.skippedFolders > 0) "\n(не удалось прочитать папок: ${state.skippedFolders})" else ""
                )
                state is ScanState.Done -> MovieList(
                    movies = state.movies,
                    folders = state.folders,
                    dir = currentDir,
                    onOpenDir = { currentDir = it },
                    settings = settings,
                    posters = posters,
                    ratings = ratings,
                    videoMeta = videoMeta,
                    onPlay = onPlay,
                    skippedFolders = state.skippedFolders,
                    scanning = state.scanning,
                    scanProgress = scanProgress,
                    scanGeneration = scanGeneration,
                    onRequestDetails = onRequestDetails,
                    focusKey = pendingFocus,
                    startKey = pendingKey,
                    startOffset = pendingOffset,
                    onRestored = { pendingKey = null; pendingFocus = null },
                    onPosition = onPosition,
                    onRescan = onRescan,
                    onOpenSettings = onOpenSettings,
                    onBack = backAction
                )
                else -> Message("Нажмите «обновить», чтобы просканировать папку")
            }
        }
    }

    // Сетевая папка недоступна (показан сохранённый список или экран ошибки) — предупреждаем, что фильмы могут не открыться.
    // Ошибки входа (неверный логин/пароль) сюда не относятся: для них есть своя подсказка.
    var dismissedWarning by remember { mutableStateOf(false) }
    val unavailable = (state is ScanState.Done && state.unavailable) ||
        (state is ScanState.Error && authHint(state.message).isEmpty())
    LaunchedEffect(unavailable) { if (!unavailable) dismissedWarning = false }
    if (unavailable && !dismissedWarning) {
        AlertDialog(
            onDismissRequest = { dismissedWarning = true },
            title = { Text("Сетевая папка недоступна") },
            text = {
                Text(
                    if (state is ScanState.Done)
                        "Не удалось подключиться к сетевой папке. Показан сохранённый список — фильмы могут быть недоступны."
                    else
                        "Не удалось подключиться к сетевой папке. Фильмы могут быть недоступны."
                )
            },
            confirmButton = {
                FocusTextButton(onClick = { dismissedWarning = true }) { Text("OK") }
            }
        )
    }

}

/** Подсказка, если сервер не пустил без логина/пароля. */
private fun authHint(error: String): String =
    if (error.contains("Access is denied") || error.contains("Logon failure")) {
        "\n\nС компьютера папка открывается под вашей учётной записью Windows — Проводник подставляет её сам. " +
            "Укажите в настройках (шестерёнка) логин и пароль этого пользователя Windows. " +
            "Для учётной записи Microsoft нужен пароль аккаунта, а не PIN."
    } else ""

/** Узкая панель управления для экранов без списка (загрузка, ошибка, пустая папка). */
@Composable
private fun CompactTopBar(
    title: String,
    onBack: (() -> Unit)?,
    onRescan: () -> Unit,
    rescanEnabled: Boolean,
    onOpenSettings: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .statusBarsPadding()
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
            }
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(start = if (onBack == null) 16.dp else 0.dp)
        )
        IconButton(onClick = onRescan, enabled = rescanEnabled) {
            Icon(Icons.Default.Refresh, contentDescription = "Сканировать заново")
        }
        IconButton(onClick = onOpenSettings) {
            Icon(Icons.Default.Settings, contentDescription = "Настройки")
        }
        AboutButton()
    }
}

/** Кнопка «i» в кружке: открывает окно с информацией об авторах. */
@Composable
internal fun AboutButton() {
    var show by remember { mutableStateOf(false) }
    val aboutContext = androidx.compose.ui.platform.LocalContext.current
    val appVersion = remember {
        runCatching {
            aboutContext.packageManager.getPackageInfo(aboutContext.packageName, 0).versionName
        }.getOrNull() ?: "?"
    }
    IconButton(onClick = { show = true }) {
        Icon(Icons.Outlined.Info, contentDescription = "О программе")
    }
    if (show) {
        AlertDialog(
            onDismissRequest = { show = false },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "Авторы программы Беззубов\u00A0Александр и Claude\u00A0Sonnet\u00A05.5",
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                    Text(
                        "2026 год",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                    Text(
                        "Версия $appVersion",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            },
            confirmButton = { FocusTextButton(onClick = { show = false }) { Text("OK") } }
        )
    }
}

@Composable
private fun Message(text: String) {
    Text(
        text = text,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(24.dp)
    )
}

private data class FolderEntry(val name: String, val path: String, val count: Int, val sample: Movie?)

/** Разобранное содержимое текущей папки: считается один раз при смене списка, а не на каждую рекомпозицию. */
private class DirListing(
    val folderEntries: List<FolderEntry>,
    val fileEntries: List<Movie>,
    val rowLetters: List<String>,
    val letterTargets: LinkedHashMap<String, Int>,
    val showIndex: Boolean,
    val keys: List<String>
)

/** Общий загрузчик постеров: один кэш картинок в памяти на всё приложение, а не отдельный на каждую строку списка. */
internal object PosterImageLoader {
    @Volatile
    private var loader: ImageLoader? = null

    fun get(context: Context): ImageLoader = loader ?: synchronized(this) {
        loader ?: ImageLoader.Builder(context.applicationContext)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { Net.client })) }
            .build()
            .also { loader = it }
    }
}

@Composable
private fun PosterBox(posterUrl: String?, description: String, badge: String?) {
    val context = LocalContext.current
    val imageLoader = remember { PosterImageLoader.get(context) }
    val hamster = androidx.compose.ui.res.painterResource(R.drawable.hamster_placeholder)
    Box(
        modifier = Modifier
            .size(width = 56.dp, height = 84.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        if (posterUrl != null) {
            // Пока постер грузится или если он не загрузился — показываем хомяка
            AsyncImage(
                model = posterUrl,
                imageLoader = imageLoader,
                contentDescription = description,
                contentScale = ContentScale.Crop,
                placeholder = hamster,
                error = hamster,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            androidx.compose.foundation.Image(
                painter = hamster,
                contentDescription = description,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
        if (badge != null) {
            // Значок папки в правом нижнем углу постера, без подложки (тень — чтобы читался на светлом)
            Text(
                text = badge,
                fontSize = 12.sp,
                style = androidx.compose.ui.text.TextStyle(
                    shadow = androidx.compose.ui.graphics.Shadow(
                        color = Color(0xAA000000),
                        offset = androidx.compose.ui.geometry.Offset(0f, 2f),
                        blurRadius = 6f
                    )
                ),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 1.dp)
            )
        }
    }
}

@Composable
private fun MovieList(
    movies: List<Movie>,
    folders: List<String> = emptyList(),
    dir: String,
    onOpenDir: (String) -> Unit,
    settings: ShareSettings,
    posters: Map<String, String>,
    ratings: Map<String, Double>,
    videoMeta: Map<String, VideoMeta>,
    onPlay: (Movie) -> Unit,
    skippedFolders: Int = 0,
    scanning: Boolean = false,
    scanProgress: String = "",
    scanGeneration: Int = 0,
    onRequestDetails: (Movie) -> Unit = {},
    startKey: String? = null,
    startOffset: Int = 0,
    focusKey: String? = null,
    onRestored: () -> Unit = {},
    onPosition: (String, String?, Int) -> Unit = { _, _, _ -> },
    onRescan: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onBack: (() -> Unit)? = null
) {
    val context = LocalContext.current
    // Время, на котором остановился просмотр, и отметка «просмотрен» (перечитывается при возврате из плеера)
    val resumeStore = remember { ResumeStore(context) }

    // Ключ сортировки без пробелов: «а зори» и «в поле» стоят среди «аз…» и «вп…», как и в индексе
    fun sortKey(name: String) = name.lowercase().replace('ё', 'е').filterNot { it.isWhitespace() }

    // Алфавитный указатель. Обычно ключ — первая буква названия (русская или английская),
    // цифры и символы попадают в «#». Если в папке больше 20 строк и все они на одну букву,
    // ключом становятся первые три буквы (пробелы пропускаются), чтобы всё равно можно было искать по алфавиту.
    // На верхнем уровне (dir пустой) ключ всегда одна буква.
    fun letterKey(title: String, maxLetters: Int): String {
        val s = title.trim()
        val c = s.firstOrNull() ?: return "#"
        if (!c.isLetter()) return "#"
        if (maxLetters <= 1) return c.uppercaseChar().toString()
        val sb = StringBuilder()
        for (ch in s) {
            if (ch.isWhitespace()) continue
            if (!ch.isLetter()) break
            sb.append(ch.uppercaseChar())
            if (sb.length >= maxLetters) break
        }
        return sb.toString()
    }

    // Разбор списка (тысячи фильмов) — только при смене содержимого папки, а не на каждую рекомпозицию:
    // при прокрутке меняются currentLetter и scrolling, и без remember всё пересчитывалось бы заново.
    val listing = remember(movies, folders, dir) {
        // Содержимое текущей папки: подпапки и файлы, лежащие прямо в ней.
        // Подпапки берутся из структуры каталогов (она приходит раньше файлов), фильмы — для счётчика и постера.
        val prefix = if (dir.isEmpty()) "" else "$dir/"
        val movieGroups = mutableMapOf<String, MutableList<Movie>>()
        val files = mutableListOf<Movie>()
        for (movie in movies) {
            if (!movie.relativePath.startsWith(prefix)) continue
            val rest = movie.relativePath.removePrefix(prefix)
            val slash = rest.indexOf('/')
            if (slash < 0) files += movie else movieGroups.getOrPut(rest.substring(0, slash)) { mutableListOf() } += movie
        }
        val folderNames = LinkedHashSet<String>()
        folderNames.addAll(movieGroups.keys)
        for (f in folders) {
            if (!f.startsWith(prefix) || f.length <= prefix.length) continue
            val name = f.removePrefix(prefix).removeSuffix("/")
            if (name.isNotEmpty() && !name.contains('/')) folderNames.add(name)
        }
        val folderEntries = folderNames.map { name ->
            val inside = movieGroups[name]
            // Для значка папки достаточно первого фильма внутри: его постер запросится, когда папка на экране
            FolderEntry(name, prefix + name, inside?.size ?: 0, inside?.firstOrNull())
        }.sortedBy { sortKey(it.name) }
        val fileEntries = files.sortedBy { sortKey(it.title) }

        val rowTitles = folderEntries.map { it.name } + fileEntries.map { it.title }
        val useLongKeys = dir.isNotEmpty() && rowTitles.size >= 30 &&
            rowTitles.map { letterKey(it, 1) }.filter { it != "#" }.distinct().size <= 1
        val rowLetters = rowTitles.map { letterKey(it, if (useLongKeys) 3 else 1) }
        val letterTargets = LinkedHashMap<String, Int>()
        rowLetters.forEachIndexed { i, k -> letterTargets.putIfAbsent(k, i) }
        // Указатель нужен только в длинных списках: меньше 30 строк — не показываем
        val showIndex = rowTitles.size >= 30 && letterTargets.size > 1
        val keys = folderEntries.map { "dir:" + it.path } + fileEntries.map { it.relativePath }
        DirListing(folderEntries, fileEntries, rowLetters, letterTargets, showIndex, keys)
    }
    val folderEntries = listing.folderEntries
    val fileEntries = listing.fileEntries
    val rowLetters = listing.rowLetters
    val letterTargets = listing.letterTargets
    val showIndex = listing.showIndex
    val keys = listing.keys

    // Новое состояние прокрутки для каждой папки, чтобы вложенная папка открывалась сверху
    val listState = remember(dir) { androidx.compose.foundation.lazy.LazyListState() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val currentKeys by androidx.compose.runtime.rememberUpdatedState(keys)
    var restored by remember(dir) { mutableStateOf(startKey == null) }

    // Пока список быстро листают (пультом или пальцем), запросы постеров и характеристик приостанавливаем,
    // чтобы не грузить сеть зря. Возобновляем через небольшую паузу после остановки прокрутки.
    var scrolling by remember(dir) { mutableStateOf(false) }
    // Буква первой видимой строки — показывается крупно во время прокрутки
    var currentLetter by remember(dir) { mutableStateOf<String?>(null) }
    // Строка-курсор списка: последняя сфокусированная строка или строка, выбранная буквой указателя (OK).
    // Храним ключ строки, а не индекс: при обновлении списка во время сканирования индекс мог бы сдвинуться.
    var cursorKey by remember(dir) { mutableStateOf<String?>(null) }
    // Возврат из указателя в список: строка-курсор (индекс, метка запроса) получает FocusRequester и фокус.
    var focusRow by remember(dir) { mutableStateOf<Pair<Int, Long>?>(null) }
    val rowRequester = remember(dir) { FocusRequester() }
    LaunchedEffect(focusRow) {
        if (focusRow != null) runCatching { rowRequester.requestFocus() }
    }
    LaunchedEffect(listState, rowLetters) {
        androidx.compose.runtime.snapshotFlow {
            // Буква плавно «едет» от первой строки (список наверху) к последней (список внизу), и всегда
            // из числа видимых строк. Так в конце списка показывается «Я», а при движении вверх буква
            // меняется по порядку («Я», «Ю», «Э»…), без скачка к первой видимой строке.
            val info = listState.layoutInfo
            val visible = info.visibleItemsInfo
            val total = info.totalItemsCount
            val first = visible.firstOrNull()
            if (first == null || total <= 1) 0 else {
                val avg = visible.sumOf { it.size }.toFloat() / visible.size
                val viewport = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
                val onScreen = if (avg > 0f) viewport / avg else visible.size.toFloat()
                val pos = listState.firstVisibleItemIndex +
                    (if (first.size > 0) listState.firstVisibleItemScrollOffset.toFloat() / first.size else 0f)
                val maxPos = total - onScreen
                if (maxPos <= 0f) listState.firstVisibleItemIndex
                else Math.round(pos * (total - 1) / maxPos).coerceIn(0, total - 1)
            }
        }.collect { idx ->
            currentLetter = rowLetters.getOrNull(idx)
        }
    }
    LaunchedEffect(listState) {
        androidx.compose.runtime.snapshotFlow { listState.isScrollInProgress }
            .collectLatest { inProgress ->
                if (inProgress) {
                    scrolling = true
                } else {
                    kotlinx.coroutines.delay(400)
                    scrolling = false
                }
            }
    }

    // Возвращаемся к строке, на которой остановились. Список мог ещё не догрузиться — ждём, пока строка появится.
    LaunchedEffect(keys.size, startKey, scanning) {
        if (!restored && startKey != null) {
            val idx = keys.indexOf(startKey)
            if (idx >= 0) {
                listState.scrollToItem(idx, startOffset)
                // Если особой строки для курсора нет (например, при запуске программы), курсор — на стартовой строке
                val focusIdx = if (focusKey != null) keys.indexOf(focusKey) else idx
                if (focusIdx >= 0) {
                    // Курсор на строку, к которой вернулись (запущенный фильм или папка, из которой вышли).
                    // Если её не видно или она и есть стартовая — ставим по центру экрана.
                    var info = listState.layoutInfo
                    var item = info.visibleItemsInfo.firstOrNull { it.index == focusIdx }
                    var center = focusKey == startKey
                    if (item == null) {
                        listState.scrollToItem(focusIdx, 0)
                        info = listState.layoutInfo
                        item = info.visibleItemsInfo.firstOrNull { it.index == focusIdx }
                        center = true
                    }
                    if (item != null && center) {
                        val mid = (info.viewportStartOffset + info.viewportEndOffset) / 2f
                        listState.scrollBy(item.offset + item.size / 2f - mid)
                    }
                    cursorKey = focusKey ?: startKey
                    focusRow = focusIdx to System.nanoTime()
                }
                restored = true
                onRestored()
            } else if (!scanning) {
                restored = true // строки уже нет (файл удалён) — остаёмся наверху
                onRestored()
            }
        }
    }
    // Вошли в папку без запомненного места: по умолчанию Android ставит фокус на кнопку верхнего меню,
    // а пока фокус там, алфавитный указатель скрыт. Поэтому ставим курсор на первую строку списка — один раз на папку.
    var autoFocused by remember(dir) { mutableStateOf(false) }
    LaunchedEffect(dir, restored, keys.isNotEmpty()) {
        if (autoFocused || !restored || keys.isEmpty()) return@LaunchedEffect
        autoFocused = true
        if (cursorKey == null && focusRow == null) {
            cursorKey = keys.first()
            focusRow = 0 to System.nanoTime()
        }
    }
    // Запоминаем текущую папку и первую видимую строку
    LaunchedEffect(dir, restored) {
        if (!restored) return@LaunchedEffect
        androidx.compose.runtime.snapshotFlow {
            listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
        }.collect { (i, off) ->
            onPosition(dir, currentKeys.getOrNull(i), off)
        }
    }

    androidx.compose.foundation.layout.BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val availableHeight = maxHeight
        // Переходы пультом между списком и указателем: геометрически они перекрываются, поэтому связываем явно
        val listRequester = remember { FocusRequester() }
        val indexRequester = remember { FocusRequester() }
        // Верхнее меню (назад, обновить, настройки, о программе): первая кнопка получает фокус по трём быстрым «вверх».
        // Пока фокус в верхнем меню, алфавитный указатель скрыт: он перекрывает это меню.
        val topBarRequester = remember { FocusRequester() }
        var topBarFocused by remember { mutableStateOf(false) }
        // Реальная высота верхней панели: указатель размещается ниже неё
        var topBarHeightPx by remember { mutableStateOf(0) }
        Column(modifier = Modifier.fillMaxSize()) {
            // Одна компактная строка вместо шапки «Фильмы»: навигация, состояние сканирования и кнопки.
            // Закреплена над списком и не прокручивается вместе с ним.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { topBarFocused = it.hasFocus }
                    .onSizeChanged { topBarHeightPx = it.height }
                    .background(MaterialTheme.colorScheme.surface)
            ) {
                if (onBack != null) {
                    IconButton(onClick = onBack, modifier = Modifier.focusRequester(topBarRequester)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                    }
                }
                Text(
                    text = (if (dir.isNotEmpty()) dir.substringAfterLast('/') + " · " else "") +
                        "Папок:${folderEntries.size}, файлов: ${fileEntries.size}" +
                        (if (dir.isEmpty() && skippedFolders > 0) " · без доступа папок: $skippedFolders" else "") +
                        (if (scanning) " · " + (scanProgress.ifEmpty { "сканируем…" }) else ""),
                    style = MaterialTheme.typography.labelLarge,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = if (onBack == null) 16.dp else 4.dp, end = 4.dp)
                )
                IconButton(
                    onClick = onRescan,
                    enabled = settings.path.isNotBlank(),
                    // В корне кнопки «Назад» нет — первой кнопкой верхнего меню становится «обновить»
                    modifier = if (onBack == null) Modifier.focusRequester(topBarRequester) else Modifier
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Сканировать заново")
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(Icons.Default.Settings, contentDescription = "Настройки")
                }
                AboutButton()
            }
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .focusRequester(listRequester)
                    .focusGroup()
                    .onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) false
                        else if (showIndex && e.key == Key.DirectionRight) {
                            runCatching { indexRequester.requestFocus() }.isSuccess
                        } else if (e.key == Key.DirectionUp && listState.firstVisibleItemIndex == 0 &&
                            cursorKey != null && cursorKey == keys.firstOrNull()
                        ) {
                            // «Вверх» с первой строки — в верхнее меню, а не в указатель, который его перекрывает
                            runCatching { topBarRequester.requestFocus() }.isSuccess
                        } else false
                    }
                    // Три быстрых «вверх» — курсор в верхнее меню (назад, обновить, настройки, о программе)
                    .onTripleUp { runCatching { topBarRequester.requestFocus() } }
            ) {
            if (folderEntries.isEmpty() && fileEntries.isEmpty()) {
                item {
                    Text(
                        text = if (scanning) "Папка ещё сканируется, содержимое появится здесь…" else "В этой папке ничего не найдено",
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
            itemsIndexed(folderEntries, key = { _, it -> "dir:" + it.path }) { index, folder ->
                // Строка появилась на экране — просим постер для фильма-представителя папки
                val sample = folder.sample
                LaunchedEffect(scanGeneration, folder.path, scrolling) {
                    if (!scrolling && sample != null) onRequestDetails(sample)
                }
                ListItem(
                    modifier = Modifier
                        .then(if (focusRow?.first == index) Modifier.focusRequester(rowRequester) else Modifier)
                        .onFocusChanged { if (it.isFocused) cursorKey = "dir:" + folder.path }
                        .clickable { onOpenDir(folder.path) },
                    leadingContent = { PosterBox(sample?.let { posters[it.url] }, folder.name, "📁") },
                    headlineContent = { Text(folder.name) },
                    supportingContent = { Text("Видео: ${folder.count}") }
                )
                HorizontalDivider()
            }
            itemsIndexed(fileEntries, key = { _, it -> it.relativePath }) { index, movie ->
                val rowIndex = folderEntries.size + index
                // Постер и характеристики грузим только для строк, попавших на экран (плюс небольшой запас LazyColumn)
                LaunchedEffect(scanGeneration, movie.url, scrolling) {
                    if (!scrolling) onRequestDetails(movie)
                }
                ListItem(
                    modifier = Modifier
                        .then(if (focusRow?.first == rowIndex) Modifier.focusRequester(rowRequester) else Modifier)
                        .onFocusChanged { if (it.isFocused) cursorKey = movie.relativePath }
                        .clickable { onPlay(movie) },
                    leadingContent = { PosterBox(movie.let { posters[it.url] }, movie.title, null) },
                    headlineContent = { Text(movie.title) },
                    supportingContent = {
                        val meta = videoMeta[movie.url]
                        val text = remember(movie, meta) {
                            val info = if (meta != null) {
                                movie.copy(
                                    width = meta.width.takeIf { it > 0 } ?: movie.width,
                                    height = meta.height.takeIf { it > 0 } ?: movie.height,
                                    durationMs = meta.durationMs
                                )
                            } else movie
                            val details = videoInfo(context, info)
                            // «просмотрен» для досмотренного до конца или «просмотрено до Ч:ММ:СС»
                            val resume = resumeLabel(resumeStore.get(movie.url), resumeStore.isWatched(movie.url))
                            if (resume != null) "$resume • $details" else details
                        }
                        val rating = ratings[movie.url]
                        if (rating == null) {
                            Text(text)
                        } else {
                            // Рейтинг TMDB выделен цветом: зелёный ≥ 7, жёлтый ≥ 5, красный ниже
                            val color = when {
                                rating >= 7.0 -> Color(0xFF2E9E4F)
                                rating >= 5.0 -> Color(0xFFE0A800)
                                else -> Color(0xFFD64545)
                            }
                            Text(buildAnnotatedString {
                                withStyle(SpanStyle(color = color, fontWeight = FontWeight.Bold)) {
                                    append("★ " + String.format(java.util.Locale.US, "%.1f", rating))
                                }
                                append(" · ")
                                append(text)
                            })
                        }
                    }
                )
                HorizontalDivider()
            }
            }
        }

        // Алфавитный указатель справа. Если букв много (русские + английские), показываем в две колонки.
        if (showIndex && !topBarFocused) {
            val entries = letterTargets.entries.toList()
            // Сколько букв помещается по высоте (в альбомной ориентации — меньше), остальные уходят в новые колонки
            val itemHeight = with(androidx.compose.ui.platform.LocalDensity.current) { 12.sp.toDp() } + 2.dp
            val density = androidx.compose.ui.platform.LocalDensity.current
            // Указатель живёт в области под верхней панелью: высота уменьшается на панель, центр сдвигается вниз на её половину
            val topBarHeight = with(density) { topBarHeightPx.toDp() }
            val perColumn = ((availableHeight - topBarHeight - 16.dp) / itemHeight).toInt().coerceAtLeast(1)
            val columns = entries.chunked(perColumn)
            // Во время прокрутки указатель уезжает за правый край, после остановки возвращается.
            // Сдвиг равен реальной ширине панели: она зависит от числа столбцов и длины подписей,
            // а фиксированные 160 dp не хватали при 4 и более столбцах.
            var indexWidthPx by remember { mutableStateOf(0) }
            val hideDistance = with(density) { indexWidthPx.toDp() } + 8.dp
            val indexSlide by androidx.compose.animation.core.animateDpAsState(
                targetValue = if (scrolling) hideDistance else 0.dp,
                label = "indexSlide"
            )
            androidx.compose.foundation.layout.Row(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .onSizeChanged { indexWidthPx = it.width }
                    .offset(x = indexSlide, y = topBarHeight / 2)
                    .padding(end = 2.dp)
                    .background(
                        MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                        RoundedCornerShape(6.dp)
                    )
                    .padding(horizontal = 2.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                columns.forEachIndexed { colIndex, column ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        column.forEach { (letter, pos) ->
                            val active = scrolling && letter == currentLetter
                            // Английские буквы — другим цветом, чем русские
                            val first = letter.firstOrNull()
                            val latin = first != null && first in 'A'..'Z'
                            val baseColor = if (latin) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
                            var letterFocused by remember { mutableStateOf(false) }
                            val isTarget = letter == (currentLetter ?: entries.first().key)
                            Text(
                                text = letter,
                                fontSize = 11.sp,
                                lineHeight = 12.sp,
                                fontWeight = if (active || letterFocused) androidx.compose.ui.text.font.FontWeight.Bold else null,
                                color = if (letterFocused) MaterialTheme.colorScheme.onPrimary
                                else if (active) MaterialTheme.colorScheme.error else baseColor,
                                modifier = Modifier
                                    // Фиксированная высота ровно как в расчёте perColumn: иначе при другой плотности
                                    // экрана или масштабе шрифта колонка выше экрана и нижние буквы обрезаются
                                    .height(itemHeight)
                                    .then(if (isTarget) Modifier.focusRequester(indexRequester) else Modifier)
                                    .onFocusChanged { letterFocused = it.isFocused }
                                    .focusProperties {
                                        // Из крайнего левого столбца влево уходим в список (обрабатывается ниже),
                                        // из остальных столбцов — в соседний столбец стандартным поиском фокуса
                                        if (colIndex == 0) left = FocusRequester.Cancel
                                    }
                                    .onPreviewKeyEvent { e ->
                                        if (colIndex == 0 && e.type == KeyEventType.KeyDown && e.key == Key.DirectionLeft) {
                                            // Возврат в список: фокус на строку-курсор (последнюю выбранную буквой OK
                                            // или сфокусированную), а не на букву левого столбца. Если строки-курсора нет
                                            // или она уже не в списке — на первое совпадение буквы.
                                            // Если строка за пределами экрана — прокручиваем к ней, как при нажатии OK на букве.
                                            scope.launch {
                                                val target = cursorKey?.let { k -> keys.indexOf(k) }?.takeIf { it >= 0 } ?: pos
                                                if (listState.layoutInfo.visibleItemsInfo.none { it.index == target }) {
                                                    listState.scrollToItem(target, 0)
                                                    val info = listState.layoutInfo
                                                    val item = info.visibleItemsInfo.firstOrNull { it.index == target }
                                                    if (item != null) {
                                                        val center = (info.viewportStartOffset + info.viewportEndOffset) / 2f
                                                        listState.scrollBy(item.offset + item.size / 2f - center)
                                                    }
                                                }
                                                focusRow = target to System.nanoTime()
                                            }
                                            true
                                        } else false
                                    }
                                    .background(
                                        if (letterFocused) MaterialTheme.colorScheme.primary else Color.Transparent,
                                        RoundedCornerShape(4.dp)
                                    )
                                    .clickable {
                                        cursorKey = keys.getOrNull(pos)
                                        scope.launch {
                                            listState.scrollToItem(pos, 0)
                                            // Выбранная строка — по центру экрана (если список позволяет)
                                            val info = listState.layoutInfo
                                            val item = info.visibleItemsInfo.firstOrNull { it.index == pos }
                                            if (item != null) {
                                                val center = (info.viewportStartOffset + info.viewportEndOffset) / 2f
                                                listState.scrollBy(item.offset + item.size / 2f - center)
                                            }
                                            // Курсор сразу переходит на выбранную строку (как при возврате стрелкой влево)
                                            focusRow = pos to System.nanoTime()
                                        }
                                    }
                                    .padding(horizontal = 4.dp)
                                    .wrapContentHeight(Alignment.CenterVertically)
                            )
                        }
                    }
                }
            }
        }

        // Крупная буква текущей позиции во время прокрутки — только если в списке есть разные буквы
        val letter = currentLetter
        if (scrolling && letter != null && showIndex) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 12.dp)
                    .size(64.dp)
                    .background(
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                        RoundedCornerShape(16.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = letter,
                    color = MaterialTheme.colorScheme.onPrimary,
                    fontSize = when {
                        letter.length >= 3 -> 20.sp
                        letter.length == 2 -> 26.sp
                        else -> 36.sp
                    },
                    maxLines = 1,
                    softWrap = false,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                )
            }
        }
    }
}

/** Краткие характеристики файла: размер • разрешение • длительность • формат. */
private fun videoInfo(context: Context, movie: Movie): String {
    val parts = buildList {
        add(Formatter.formatShortFileSize(context, movie.sizeBytes))
        if (movie.width > 0 && movie.height > 0) add("${movie.width}×${movie.height}")
        if (movie.durationMs > 0) add(formatDuration(movie.durationMs))
        if (movie.extension.isNotBlank()) add(movie.extension)
    }
    return parts.joinToString(" • ")
}

private fun formatDuration(ms: Long): String {
    val totalMin = Math.round(ms / 60000.0)
    val h = totalMin / 60
    val m = totalMin % 60
    return when {
        h > 0 -> "$h ч $m мин"
        else -> "$m мин"
    }
}

/**
 * Поле ввода, у которого экранная клавиатура появляется только по нажатию OK/Enter на пульте (или касанию).
 * При перемещении фокуса стрелками клавиатура не открывается. Сессия ввода откладывается до тех пор,
 * пока пользователь не «войдёт» в поле; при потере фокуса режим ввода сбрасывается.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun OkToType(content: @Composable (Modifier) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    androidx.compose.ui.platform.InterceptPlatformTextInput(
        interceptor = { request, next ->
            androidx.compose.runtime.snapshotFlow { editing }.first { it }
            next.startInputMethod(request)
        }
    ) {
        content(
            Modifier
                .onFocusChanged { if (!it.hasFocus) editing = false }
                .onPreviewKeyEvent { e ->
                    val ok = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                    val down = e.key == Key.DirectionDown
                    val up = e.key == Key.DirectionUp
                    when {
                        ok && e.type == KeyEventType.KeyDown -> {
                            if (editing) keyboard?.show() else editing = true
                            true
                        }
                        // Вне режима ввода стрелки вверх/вниз уводят фокус из поля,
                        // иначе текстовое поле «съедает» их и с пульта не попасть к элементам ниже
                        (down || up) && e.type == KeyEventType.KeyDown && !editing -> {
                            focusManager.moveFocus(if (down) androidx.compose.ui.focus.FocusDirection.Down
                            else androidx.compose.ui.focus.FocusDirection.Up)
                            true
                        }
                        else -> false
                    }
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        editing = true
                    }
                }
        )
    }
}

/** Состояние пункта «Проверка обновления» в настройках. */
private sealed interface UpdateCheckUi {
    data object Idle : UpdateCheckUi
    data object Checking : UpdateCheckUi
    data class UpToDate(val version: String) : UpdateCheckUi
    data class Available(val info: UpdateInfo) : UpdateCheckUi
    data class Downloading(val info: UpdateInfo, val downloaded: Long, val total: Long) : UpdateCheckUi
    data class NeedPermission(val version: String) : UpdateCheckUi
    data class Installing(val version: String) : UpdateCheckUi
    data class Error(val message: String) : UpdateCheckUi
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    initial: ShareSettings,
    resourceName: String,
    resourcePath: String,
    onBack: () -> Unit,
    onSave: (ShareSettings) -> Unit,
    onOverlayChange: (Boolean) -> Unit = {},
    profiles: List<ShareProfile> = emptyList(),
    onClearProfileCache: (String) -> Unit = {},
    onEditResource: () -> Unit = {},
    onSwitchResource: () -> Unit = {}
) {
    var tmdbKey by rememberSaveable { mutableStateOf(initial.tmdbKey) }
    var showOverlay by rememberSaveable { mutableStateOf(initial.showOverlay) }
    var showSubtitles by rememberSaveable { mutableStateOf(initial.showSubtitles) }
    var confirmClearCache by remember { mutableStateOf<ShareProfile?>(null) }
    var clearedIds by remember { mutableStateOf(emptySet<String>()) }
    val settingsScroll = androidx.compose.foundation.rememberScrollState()
    val settingsFirst = remember { FocusRequester() }
    val settingsScope = androidx.compose.runtime.rememberCoroutineScope()
    val context = LocalContext.current
    val currentVersion = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        }.getOrDefault("")
    }
    var updateState by remember { mutableStateOf<UpdateCheckUi>(UpdateCheckUi.Idle) }
    var pendingInstall by remember { mutableStateOf<Pair<File, String>?>(null) }
    // Пользователь вернулся с экрана «Установка неизвестных приложений» — если разрешил, запускаем установщик
    val installPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val pending = pendingInstall
        pendingInstall = null
        if (pending != null && pending.first.exists()) {
            if (UpdateChecker.canInstallPackages(context)) {
                val launched = runCatching { UpdateChecker.installApk(context, pending.first) }.isSuccess
                updateState = if (launched) UpdateCheckUi.Installing(pending.second)
                else UpdateCheckUi.Error("Не удалось открыть системный установщик")
            } else {
                updateState = UpdateCheckUi.Error("Установка из этого приложения запрещена. Разрешите её в настройках и проверьте обновление снова.")
            }
        }
    }

    fun checkUpdate() {
        if (updateState is UpdateCheckUi.Checking || updateState is UpdateCheckUi.Downloading) return
        updateState = UpdateCheckUi.Checking
        settingsScope.launch {
            updateState = try {
                when (val result = withContext(Dispatchers.IO) { UpdateChecker.checkForUpdate(currentVersion) }) {
                    is UpdateCheckResult.UpToDate -> UpdateCheckUi.UpToDate(result.currentVersion)
                    is UpdateCheckResult.Available -> UpdateCheckUi.Available(result.info)
                }
            } catch (e: Exception) {
                UpdateCheckUi.Error("Не удалось проверить обновления: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun startDownload(info: UpdateInfo) {
        if (updateState is UpdateCheckUi.Downloading) return
        updateState = UpdateCheckUi.Downloading(info, 0L, info.apkSize)
        settingsScope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    UpdateChecker.downloadApk(
                        url = info.apkUrl,
                        dest = UpdateChecker.apkFile(context, info.version)
                    ) { downloaded, total ->
                        val full = if (total > 0L) total else info.apkSize
                        // Обновляем прогресс в главном потоке
                        settingsScope.launch {
                            if (updateState is UpdateCheckUi.Downloading) {
                                updateState = UpdateCheckUi.Downloading(info, downloaded, full)
                            }
                        }
                    }
                }
                if (UpdateChecker.canInstallPackages(context)) {
                    val launched = runCatching { UpdateChecker.installApk(context, file) }.isSuccess
                    updateState = if (launched) UpdateCheckUi.Installing(info.version)
                    else UpdateCheckUi.Error("Не удалось открыть системный установщик")
                } else {
                    pendingInstall = file to info.version
                    updateState = UpdateCheckUi.NeedPermission(info.version)
                    runCatching { installPermissionLauncher.launch(UpdateChecker.unknownSourcesSettingsIntent(context)) }
                        .onFailure { updateState = UpdateCheckUi.Error("Не удалось открыть настройки разрешения установки") }
                }
            } catch (e: Exception) {
                updateState = UpdateCheckUi.Error("Не удалось скачать обновление: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("Настройки") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.focusRequester(settingsFirst)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                // Прокрутка: на ТВ и в альбомной ориентации все поля по высоте не помещаются,
                // а при навигации пультом фокус на кнопке сам подводит её в видимую область.
                .verticalScroll(settingsScroll)
                // Три быстрых «вверх» — курсор в верхнее меню (стрелка «назад»), список прокручивается в начало
                .onTripleUp {
                    settingsScope.launch {
                        settingsScroll.scrollTo(0)
                        runCatching { settingsFirst.requestFocus() }
                    }
                }
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Настройки, открытые с экрана выбора ресурса, показываются без блока ресурса:
            // активного ресурса ещё нет, а менять ресурсы можно в самом списке
            if (resourcePath.isNotBlank()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Сетевой ресурс", style = MaterialTheme.typography.labelLarge)
                    Text(resourceName, style = MaterialTheme.typography.titleMedium)
                    Text(resourcePath, style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    FocusButton(onClick = onEditResource, modifier = Modifier.weight(1f)) { Text("Изменить") }
                    FocusButton(onClick = onSwitchResource, modifier = Modifier.weight(1f)) { Text("Сменить ресурс") }
                }
                HorizontalDivider()
            }
            OkToType { m -> OutlinedTextField(
                value = tmdbKey,
                onValueChange = { tmdbKey = it },
                label = { Text("TMDB API-ключ") },
                supportingText = {
                    Text("Можно заменить своим ключом (themoviedb.org → Settings → API). Если очистить поле, постеры ищутся в iTunes.")
                },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth().then(m)
            ) }
            // Вся строка переключается кнопкой OK на пульте; рамка показывает фокус
            var overlayFocused by remember { mutableStateOf(false) }
            androidx.compose.foundation.layout.Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { overlayFocused = it.isFocused }
                    .border(
                        width = if (overlayFocused) 3.dp else 0.dp,
                        color = MaterialTheme.colorScheme.primary,
                        shape = RoundedCornerShape(8.dp)
                    )
                    .toggleable(
                        value = showOverlay,
                        role = androidx.compose.ui.semantics.Role.Switch,
                        onValueChange = { showOverlay = it; onOverlayChange(it) }
                    )
                    .padding(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Надписи поверх видео")
                    Text(
                        "Буферизация, диагностика и ошибки воспроизведения. Включите, если видео не показывается.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                androidx.compose.material3.Switch(checked = showOverlay, onCheckedChange = null)
            }
            var subsFocused by remember { mutableStateOf(false) }
            androidx.compose.foundation.layout.Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { subsFocused = it.isFocused }
                    .border(
                        width = if (subsFocused) 3.dp else 0.dp,
                        color = MaterialTheme.colorScheme.primary,
                        shape = RoundedCornerShape(8.dp)
                    )
                    .toggleable(
                        value = showSubtitles,
                        role = androidx.compose.ui.semantics.Role.Switch,
                        onValueChange = { showSubtitles = it }
                    )
                    .padding(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Показывать субтитры, если они есть")
                    Text(
                        "Язык: русский; если русских нет — английский.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                androidx.compose.material3.Switch(checked = showSubtitles, onCheckedChange = null)
            }
            Text("Кэш сканирования", style = MaterialTheme.typography.labelLarge)
            for (profile in profiles) {
                FocusButton(
                    onClick = { confirmClearCache = profile },
                    modifier = Modifier.fillMaxWidth(),
                    colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors()
                ) {
                    Text("Сбросить кэш: " + profile.name.ifBlank { profile.path })
                }
                if (profile.id in clearedIds) {
                    Text(
                        "Кэш «${profile.name.ifBlank { profile.path }}» очищен. При следующем сканировании папки будут прочитаны заново.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
            FocusButton(
                onClick = { onSave(initial.copy(tmdbKey = tmdbKey.trim(), showOverlay = showOverlay, showSubtitles = showSubtitles)) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Сохранить")
            }
            HorizontalDivider()
            Text("Обновления", style = MaterialTheme.typography.labelLarge)
            FocusButton(
                onClick = { checkUpdate() },
                enabled = updateState !is UpdateCheckUi.Checking && updateState !is UpdateCheckUi.Downloading,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (updateState is UpdateCheckUi.Checking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.size(8.dp))
                }
                Text(if (updateState is UpdateCheckUi.Checking) "Проверка обновлений…" else "Проверка обновления")
            }
            Text(
                when (val s = updateState) {
                    UpdateCheckUi.Idle, UpdateCheckUi.Checking -> "Текущая версия: $currentVersion"
                    is UpdateCheckUi.UpToDate -> "Установлена последняя версия: ${s.version}"
                    is UpdateCheckUi.Available -> "Доступна новая версия ${s.info.version}"
                    is UpdateCheckUi.Downloading -> "Загрузка обновления ${s.info.version}…"
                    is UpdateCheckUi.NeedPermission -> "Разрешите установку из этого приложения в открывшихся настройках"
                    is UpdateCheckUi.Installing -> "Открыт установщик версии ${s.version}. Следуйте подсказкам на экране."
                    is UpdateCheckUi.Error -> s.message
                },
                style = MaterialTheme.typography.bodySmall
            )
        }
    }

    (updateState as? UpdateCheckUi.UpToDate)?.let { upToDate ->
        AlertDialog(
            onDismissRequest = { updateState = UpdateCheckUi.Idle },
            title = { Text("Проверка обновления") },
            text = { Text("У вас установлена последняя версия: ${upToDate.version}.") },
            confirmButton = {
                FocusTextButton(onClick = { updateState = UpdateCheckUi.Idle }) { Text("OK") }
            }
        )
    }

    (updateState as? UpdateCheckUi.Error)?.let { error ->
        AlertDialog(
            onDismissRequest = { updateState = UpdateCheckUi.Idle },
            title = { Text("Проверка обновления") },
            text = { Text(error.message) },
            confirmButton = {
                FocusTextButton(onClick = { updateState = UpdateCheckUi.Idle }) { Text("OK") }
            }
        )
    }

    (updateState as? UpdateCheckUi.Available)?.let { available ->
        val info = available.info
        val sizeMb = if (info.apkSize > 0) "%.1f МБ".format(info.apkSize / 1024.0 / 1024.0) else ""
        AlertDialog(
            onDismissRequest = { updateState = UpdateCheckUi.Idle },
            title = { Text("Доступно обновление ${info.version}") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())
                ) {
                    Text("Текущая версия: $currentVersion" + if (sizeMb.isNotEmpty()) ", размер обновления: $sizeMb." else ".")
                    if (info.notes.isNotBlank()) Text(info.notes)
                    Text("Установить обновление?", fontWeight = FontWeight.Bold)
                }
            },
            confirmButton = {
                FocusTextButton(onClick = { startDownload(info) }) { Text("Установить") }
            },
            dismissButton = {
                FocusTextButton(onClick = { updateState = UpdateCheckUi.Idle }) { Text("Позже") }
            }
        )
    }

    (updateState as? UpdateCheckUi.Downloading)?.let { downloading ->
        val progress = if (downloading.total > 0L) {
            (downloading.downloaded.toFloat() / downloading.total).coerceIn(0f, 1f)
        } else 0f
        val mb = 1024L * 1024L
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Загрузка обновления ${downloading.info.version}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (downloading.total > 0L) {
                        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                        Text("${downloading.downloaded / mb} из ${downloading.total / mb} МБ (${(progress * 100).toInt()}%)")
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text("Скачано ${downloading.downloaded / mb} МБ")
                    }
                }
            },
            confirmButton = {
                FocusTextButton(onClick = {}, enabled = false) { Text("Загрузка…") }
            }
        )
    }

    if (confirmClearCache != null) {
        val target = confirmClearCache!!
        AlertDialog(
            onDismissRequest = { confirmClearCache = null },
            title = { Text("Сбросить кэш?") },
            text = {
                Text("Сохранённый список папок и фильмов ресурса «${target.name.ifBlank { target.path }}» будет удалён. Следующее сканирование этого ресурса начнётся с нуля. Остальные ресурсы не затрагиваются.")
            },
            confirmButton = {
                FocusTextButton(onClick = {
                    confirmClearCache = null
                    clearedIds = clearedIds + target.id
                    onClearProfileCache(target.id)
                }) { Text("Сбросить") }
            },
            dismissButton = {
                FocusTextButton(onClick = { confirmClearCache = null }) { Text("Отмена") }
            }
        )
    }
}
