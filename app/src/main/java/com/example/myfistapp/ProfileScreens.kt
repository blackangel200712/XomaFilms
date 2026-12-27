package com.example.myfistapp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import kotlinx.coroutines.launch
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
    onExit: () -> Unit
) {
    var deleting by remember { mutableStateOf<ShareProfile?>(null) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // Первая строка списка (или кнопка «Добавить», если ресурсов ещё нет): сюда ставится курсор по трём быстрым «вверх»
    val firstRow = remember { androidx.compose.ui.focus.FocusRequester() }
    // Кнопка «Назад» не закрывает приложение сразу, а спрашивает подтверждение
    var showExitDialog by rememberSaveable { mutableStateOf(false) }
    androidx.activity.compose.BackHandler { showExitDialog = true }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = { TopAppBar(title = { Text("Выберите сетевой ресурс") }) }
    ) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .padding(padding)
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
                ListItem(
                    modifier = Modifier
                        .then(if (profile.id == profiles.first().id) Modifier.focusRequester(firstRow) else Modifier)
                        .clickable { onSelect(profile.id) },
                    headlineContent = { Text(profile.name.ifBlank { profile.path }) },
                    supportingContent = { Text(profile.path) },
                    trailingContent = {
                        androidx.compose.foundation.layout.Row {
                            IconButton(onClick = { onEdit(profile.id) }) {
                                Icon(Icons.Default.Edit, contentDescription = "Изменить")
                            }
                            IconButton(onClick = { deleting = profile }) {
                                Icon(Icons.Default.Delete, contentDescription = "Удалить")
                            }
                        }
                    }
                )
                HorizontalDivider()
            }
            item {
                Button(
                    onClick = onAdd,
                    modifier = Modifier
                        .then(if (profiles.isEmpty()) Modifier.focusRequester(firstRow) else Modifier)
                        .fillMaxWidth()
                        .padding(16.dp)
                ) { Text("Добавить ресурс") }
            }
        }
    }

    if (showExitDialog) {
        AlertDialog(
            onDismissRequest = { showExitDialog = false },
            title = { Text("Выход") },
            text = { Text("Выйти из приложения?") },
            confirmButton = {
                TextButton(onClick = {
                    showExitDialog = false
                    onExit()
                }) { Text("Выйти") }
            },
            dismissButton = { TextButton(onClick = { showExitDialog = false }) { Text("Отмена") } }
        )
    }

    deleting?.let { profile ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Удалить ресурс?") },
            text = { Text("«${profile.name.ifBlank { profile.path }}» будет удалён из списка вместе с сохранённым списком фильмов. Файлы на сервере не затрагиваются.") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    onDelete(profile.id)
                }) { Text("Удалить") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Отмена") } }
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
            Button(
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
