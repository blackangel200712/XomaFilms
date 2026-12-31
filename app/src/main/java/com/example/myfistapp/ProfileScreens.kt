package com.example.myfistapp

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.launch
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

/** Экран в начале сеанса: выбор сетевого ресурса, с которым работать, а также добавление, правка и удаление ресурсов. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfilePickerScreen(
    profiles: List<ShareProfile>,
    onSelect: (String) -> Unit,
    onAdd: () -> Unit,
    onEdit: (String) -> Unit,
    onDelete: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onExit: () -> Unit
) {
    var deleting by remember { mutableStateOf<ShareProfile?>(null) }
    // Курсор пульта внутри выбранной строки: null — сам ресурс, 1 — «Изменить», 2 — «Удалить»
    var actionCursor by remember { mutableStateOf<Pair<String, Int>?>(null) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // Первая строка списка (или кнопка «Добавить», если ресурсов ещё нет): сюда ставится курсор по трём быстрым «вверх»
    val firstRow = remember { androidx.compose.ui.focus.FocusRequester() }
    // Кнопка «Назад» не закрывает приложение сразу, а спрашивает подтверждение
    var showExitDialog by rememberSaveable { mutableStateOf(false) }
    androidx.activity.compose.BackHandler { showExitDialog = true }

    val context = LocalContext.current
    val appVersion = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "?"
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("Выберите сетевой ресурс") },
                // Логотип программы в левом верхнем углу
                navigationIcon = {
                    Image(
                        painter = painterResource(R.drawable.ic_launcher_foreground),
                        contentDescription = "Логотип",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .padding(start = 12.dp)
                            .size(40.dp)
                            .clip(CircleShape)
                    )
                },
                // Верхнее меню: настройки и «о программе» (кнопки «сканировать заново» здесь нет — сканировать ещё нечего)
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "Настройки")
                    }
                    AboutButton()
                }
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
        ) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = 32.dp),
            modifier = Modifier
                .fillMaxSize()
                // Три быстрых «вверх» — курсор на самую верхнюю строку
                .onTripleUp {
                    scope.launch {
                        listState.scrollToItem(0)
                        runCatching { firstRow.requestFocus() }
                    }
                }
        ) {
            if (profiles.isEmpty()) {
                item {
                    Text(
                        "Сетевых ресурсов пока нет. Добавьте папку с фильмами на компьютере или NAS.",
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
            items(profiles, key = { it.id }) { profile ->
                val activeColumn = actionCursor?.takeIf { it.first == profile.id }?.second
                ListItem(
                    modifier = Modifier
                        .then(if (profile.id == profiles.first().id) Modifier.focusRequester(firstRow) else Modifier)
                        .onFocusChanged {
                            // Ушли на другой ресурс или на кнопку «Добавить» — курсор снова на самом ресурсе
                            if (!it.isFocused && actionCursor?.first == profile.id) actionCursor = null
                        }
                        .onPreviewKeyEvent { e ->
                            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            val col = actionCursor?.takeIf { it.first == profile.id }?.second
                            val center = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                            when {
                                e.key == Key.DirectionRight && col == null -> {
                                    actionCursor = profile.id to 1; true
                                }
                                e.key == Key.DirectionRight && col == 1 -> {
                                    actionCursor = profile.id to 2; true
                                }
                                e.key == Key.DirectionRight && col == 2 -> true
                                e.key == Key.DirectionLeft && col == 1 -> {
                                    actionCursor = null; true
                                }
                                e.key == Key.DirectionLeft && col == 2 -> {
                                    actionCursor = profile.id to 1; true
                                }
                                // Вверх/вниз с кнопок — возврат к списку ресурсов: снимаем курсор с кнопки
                                // и отдаём клавишу обычной навигации по строкам списка
                                (e.key == Key.DirectionUp || e.key == Key.DirectionDown) && col != null -> {
                                    actionCursor = null; false
                                }
                                center && col == 1 -> {
                                    onEdit(profile.id); true
                                }
                                center && col == 2 -> {
                                    deleting = profile; true
                                }
                                else -> false
                            }
                        }
                        .clickable { onSelect(profile.id) },
                    headlineContent = { Text(profile.name.ifBlank { profile.path }) },
                    supportingContent = { Text(profile.path) },
                    trailingContent = {
                        androidx.compose.foundation.layout.Row {
                            // Кнопки не берут фокус сами: курсором в строке управляет обработчик выше
                            IconButton(
                                onClick = { onEdit(profile.id) },
                                modifier = Modifier
                                    .focusProperties { canFocus = false }
                                    .background(
                                        color = if (activeColumn == 1) MaterialTheme.colorScheme.primary else Color.Transparent,
                                        shape = CircleShape
                                    )
                            ) {
                                Icon(
                                    Icons.Default.Edit,
                                    contentDescription = "Изменить",
                                    tint = if (activeColumn == 1) MaterialTheme.colorScheme.onPrimary else LocalContentColor.current
                                )
                            }
                            IconButton(
                                onClick = { deleting = profile },
                                modifier = Modifier
                                    .focusProperties { canFocus = false }
                                    .background(
                                        color = if (activeColumn == 2) MaterialTheme.colorScheme.primary else Color.Transparent,
                                        shape = CircleShape
                                    )
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "Удалить",
                                    tint = if (activeColumn == 2) MaterialTheme.colorScheme.onPrimary else LocalContentColor.current
                                )
                            }
                        }
                    }
                )
                HorizontalDivider()
            }
            item {
                FocusButton(
                    onClick = onAdd,
                    modifier = Modifier
                        .then(if (profiles.isEmpty()) Modifier.focusRequester(firstRow) else Modifier)
                        .fillMaxWidth()
                        .padding(16.dp)
                ) { Text("Добавить ресурс") }
            }
        }
        // Номер версии в правом нижнем углу
        Text(
            text = "Версия $appVersion",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(12.dp)
        )
        }
    }

    if (showExitDialog) {
        AlertDialog(
            onDismissRequest = { showExitDialog = false },
            title = { Text("Выход") },
            text = { Text("Выйти из приложения?") },
            confirmButton = {
                FocusTextButton(onClick = {
                    showExitDialog = false
                    onExit()
                }) { Text("Выйти") }
            },
            dismissButton = { FocusTextButton(onClick = { showExitDialog = false }) { Text("Отмена") } }
        )
    }

    deleting?.let { profile ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Удалить ресурс?") },
            text = { Text("«${profile.name.ifBlank { profile.path }}» будет удалён из списка вместе с сохранённым списком фильмов. Файлы на сервере не затрагиваются.") },
            confirmButton = {
                FocusTextButton(onClick = {
                    deleting = null
                    actionCursor = null
                    onDelete(profile.id)
                }) { Text("Удалить") }
            },
            dismissButton = { FocusTextButton(onClick = { deleting = null }) { Text("Отмена") } }
        )
    }
}

/** Добавление нового ресурса ([initial] = null) или правка существующего. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileEditScreen(
    initial: ShareProfile?,
    onBack: () -> Unit,
    onSave: (ShareProfile) -> Unit
) {
    var name by rememberSaveable { mutableStateOf(initial?.name.orEmpty()) }
    var path by rememberSaveable { mutableStateOf(initial?.path.orEmpty()) }
    var username by rememberSaveable { mutableStateOf(initial?.username.orEmpty()) }
    var password by rememberSaveable { mutableStateOf(initial?.password.orEmpty()) }
    val editScroll = rememberScrollState()
    val editScope = androidx.compose.runtime.rememberCoroutineScope()
    val firstField = remember { androidx.compose.ui.focus.FocusRequester() }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(if (initial == null) "Новый ресурс" else "Ресурс") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.focusRequester(firstField)) {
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
                .verticalScroll(editScroll)
                // Три быстрых «вверх» — курсор в верхнее меню (стрелка «назад»), форма прокручивается в начало
                .onTripleUp {
                    editScope.launch {
                        editScroll.scrollTo(0)
                        runCatching { firstField.requestFocus() }
                    }
                }
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OkToType { m -> OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Название (необязательно)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().then(m)
            ) }
            OkToType { m -> OutlinedTextField(
                value = path,
                onValueChange = { path = it },
                label = { Text("Сетевая папка") },
                placeholder = { Text("\\\\192.168.1.10\\Movies  или  smb://nas/Movies") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth().then(m)
            ) }
            OkToType { m -> OutlinedTextField(
                value = username,
                onValueChange = { username = it },
                label = { Text("Пользователь (пусто — гостевой доступ)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().then(m)
            ) }
            OkToType { m -> OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("Пароль") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth().then(m)
            ) }
            FocusButton(
                onClick = {
                    val cleanPath = path.trim()
                    val profile = ShareProfile(
                        id = initial?.id ?: java.util.UUID.randomUUID().toString(),
                        name = name.trim().ifEmpty { defaultProfileName(cleanPath) },
                        path = cleanPath,
                        username = username.trim(),
                        password = password
                    )
                    onSave(profile)
                },
                enabled = path.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Сохранить")
            }
        }
    }
}
