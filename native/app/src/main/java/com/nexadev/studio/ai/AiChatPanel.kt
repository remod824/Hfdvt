package com.nexadev.studio.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.easyide.sandbox.LinuxEnvironment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun AiChatPanel(vault: AiProviderVault, projectRoot: File, environmentId: String, linux: LinuxEnvironment, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val client = remember { AiProviderClient() }
    DisposableEffect(client) {
        onDispose { client.cancelCurrentRequest() }
    }
    val workspace = remember(projectRoot, context) { AiWorkspaceTools(projectRoot, File(context.noBackupFilesDir, "nexadev-ai-checkpoints")) }
    val historyStore = remember(projectRoot, context) { AiConversationStore(File(context.noBackupFilesDir, "nexadev-ai-history"), projectRoot) }
    val agent = remember(projectRoot, vault, historyStore) { AiCodingAgent(vault, client, workspace, historyStore) }
    val runner = remember(projectRoot, environmentId, linux) { AiCommandRunner(linux, environmentId, projectRoot) }
    val profiles = remember { mutableStateListOf<AiProviderProfile>().apply { addAll(runCatching { vault.profiles() }.getOrDefault(emptyList())) } }
    val messages = remember { mutableStateListOf<Pair<String, String>>() }
    val scope = rememberCoroutineScope()
    var providerId by remember { mutableStateOf(profiles.firstOrNull()?.id.orEmpty()) }
    var providerName by remember { mutableStateOf("") }
    var newProviderId by remember { mutableStateOf("") }
    var baseUrl by remember { mutableStateOf("https://api.openai.com/v1") }
    var apiKey by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("") }
    var discoveredModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var prompt by remember { mutableStateOf("") }
    var streamingText by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var aiRequestRunning by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var proposals by remember { mutableStateOf<List<AiWorkspaceTools.ProposedChange>>(emptyList()) }
    var undoAvailable by remember { mutableStateOf(agent.hasUndo()) }
    var pendingTest by remember { mutableStateOf<AiCommandRunner.TestTask?>(null) }
    var pendingDeleteProvider by remember { mutableStateOf<String?>(null) }
    var testOutput by remember { mutableStateOf("") }
    var testExit by remember { mutableStateOf<Int?>(null) }

    fun handle(result: AiCodingAgent.TurnResult) {
        when (result) {
            is AiCodingAgent.TurnResult.Reply -> {
                messages += "AI" to streamingText.ifBlank { result.text }
                streamingText = ""
                proposals = emptyList()
                if (result.promptTokens != null || result.completionTokens != null) {
                    status = "Токены: вход ${result.promptTokens ?: "—"}, выход ${result.completionTokens ?: "—"}"
                }
            }
            is AiCodingAgent.TurnResult.ApprovalRequired -> {
                if (streamingText.isNotBlank()) messages += "AI" to streamingText
                streamingText = ""
                proposals = result.proposals
            }
            is AiCodingAgent.TurnResult.Failed -> {
                messages += "Ошибка" to result.message
                streamingText = ""
                status = result.message
            }
        }
    }

    Dialog(onDismissRequest = {
        client.cancelCurrentRequest()
        onDismiss()
    }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxWidth(0.96f), shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("NexaDev AI", style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = {
                        client.cancelCurrentRequest()
                        onDismiss()
                    }) { Text("Закрыть") }
                }
                Text("Провайдеры и модели", style = MaterialTheme.typography.titleMedium)
                if (profiles.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    profiles.forEach { profile ->
                        OutlinedButton(onClick = {
                            providerId = profile.id
                            newProviderId = profile.id
                            providerName = profile.name
                            baseUrl = profile.baseUrl
                            discoveredModels = emptyList()
                            model = ""
                        }) { Text(profile.name.take(16)) }
                    }
                }
                OutlinedTextField(newProviderId, { newProviderId = it }, label = { Text("ID провайдера") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(providerName, { providerName = it }, label = { Text("Название") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(baseUrl, { baseUrl = it }, label = { Text("Base URL") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(apiKey, { apiKey = it }, label = { Text("API-ключ") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(), singleLine = true)
                if (providerId.isNotBlank() && profiles.any { it.id == providerId }) {
                    OutlinedButton(onClick = { pendingDeleteProvider = providerId }) {
                        Text("Удалить выбранного провайдера")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Button(onClick = {
                        val id = newProviderId.trim().lowercase()
                        val saved = runCatching { vault.save(id, providerName, baseUrl, apiKey) }.getOrDefault(false)
                        if (saved) {
                            profiles.clear(); profiles.addAll(vault.profiles())
                            providerId = id; apiKey = ""
                            status = "Ключ сохранён в Android Keystore"
                        } else status = "Не удалось сохранить: проверьте ID, URL и ключ"
                    }) { Text("Сохранить") }
                    OutlinedButton(enabled = providerId.isNotBlank(), onClick = {
                        val selected = profiles.firstOrNull { it.id == providerId } ?: return@OutlinedButton
                        busy = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                val key = runCatching { vault.apiKeyFor(providerId) }.getOrNull().orEmpty()
                                if (key.isBlank()) Result.failure(IllegalStateException("Ключ провайдера недоступен"))
                                else client.discoverModels(selected.baseUrl, key)
                            }
                            discoveredModels = result.getOrElse { emptyList() }
                            if (discoveredModels.isNotEmpty() && model.isBlank()) model = discoveredModels.first()
                            status = if (discoveredModels.isEmpty()) result.exceptionOrNull()?.message ?: "Модели не найдены" else "Найдено моделей: ${discoveredModels.size}"
                            busy = false
                        }
                    }) { Text("Загрузить модели") }
                }
                if (discoveredModels.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    discoveredModels.take(4).forEach { item -> OutlinedButton(onClick = { model = item }) { Text(item.take(18)) } }
                }
                OutlinedTextField(model, { model = it }, label = { Text("Модель") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                Text("Чат", style = MaterialTheme.typography.titleMedium)
                Column(modifier = Modifier.fillMaxWidth().heightIn(min = 70.dp, max = 210.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    messages.forEach { (who, text) -> Text("$who: $text", style = MaterialTheme.typography.bodyMedium) }
                    if (streamingText.isNotEmpty()) Text("AI: $streamingText", color = MaterialTheme.colorScheme.primary)
                    if (busy) Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) { CircularProgressIndicator(); Text("Выполняется запрос…") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(enabled = !busy && proposals.isEmpty() && providerId.isNotBlank() && model.isNotBlank(),
                        onClick = {
                            val restored = agent.restoreConversation(providerId, model)
                            if (restored != null) {
                                messages.clear()
                                messages.addAll(restored)
                                status = "История диалога восстановлена"
                            } else status = "Сохранённая история для этой модели не найдена"
                        }) { Text("Восстановить историю") }
                    OutlinedButton(enabled = !busy && proposals.isEmpty() && messages.isNotEmpty(), onClick = {
                        runCatching { agent.clearConversation() }
                            .onSuccess { messages.clear(); streamingText = ""; status = "История диалога очищена" }
                            .onFailure { status = it.message ?: "Не удалось очистить историю" }
                    }) { Text("Очистить историю") }
                }
                OutlinedTextField(prompt, { prompt = it }, label = { Text("Задача для AI") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                Button(enabled = !busy && proposals.isEmpty() && providerId.isNotBlank() && model.isNotBlank() && prompt.isNotBlank(), onClick = {
                    val text = prompt.trim(); prompt = ""; messages += "Вы" to text; streamingText = ""; busy = true; aiRequestRunning = true
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            agent.runTurnStreaming(providerId, model, text) { chunk -> scope.launch { streamingText += chunk } }
                        }
                        handle(result); busy = false; aiRequestRunning = false
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("Отправить") }
                if (aiRequestRunning) {
                    OutlinedButton(onClick = {
                        client.cancelCurrentRequest()
                        status = "Отправка запроса остановлена"
                    }, modifier = Modifier.fillMaxWidth()) { Text("Отменить запрос") }
                }

                if (proposals.isNotEmpty()) {
                    Text("Проверка изменений (${proposals.size} файлов)", style = MaterialTheme.typography.titleMedium)
                    Text("Каждый файл применяется отдельно. AI продолжит работу после решения по всем файлам.", style = MaterialTheme.typography.bodySmall)
                    Column(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                    proposals.forEach { change ->
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(change.path, style = MaterialTheme.typography.titleSmall)
                            Text(if (change.created) "Новый файл" else "Изменение существующего файла", style = MaterialTheme.typography.labelSmall)
                            Text(change.diff, modifier = Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(enabled = !busy, onClick = {
                                    busy = true
                                    scope.launch {
                                        val result = withContext(Dispatchers.IO) { runCatching { agent.reviewProposal(change.id, true) } }
                                        result.onSuccess { remaining ->
                                            proposals = remaining
                                            undoAvailable = agent.hasUndo()
                                            if (remaining.isEmpty()) {
                                                aiRequestRunning = true
                                                val next = withContext(Dispatchers.IO) {
                                                    agent.continueAfterReview { chunk -> scope.launch { streamingText += chunk } }
                                                }
                                                handle(next)
                                                aiRequestRunning = false
                                            } else status = "Файл применён. Осталось проверить: ${remaining.size}"
                                        }.onFailure { status = it.message ?: "Не удалось применить изменение" }
                                        busy = false
                                    }
                                }) { Text("Применить") }
                                OutlinedButton(enabled = !busy, onClick = {
                                    busy = true
                                    scope.launch {
                                        val result = withContext(Dispatchers.IO) { runCatching { agent.reviewProposal(change.id, false) } }
                                        result.onSuccess { remaining ->
                                            proposals = remaining
                                            if (remaining.isEmpty()) {
                                                aiRequestRunning = true
                                                val next = withContext(Dispatchers.IO) {
                                                    agent.continueAfterReview { chunk -> scope.launch { streamingText += chunk } }
                                                }
                                                handle(next)
                                                aiRequestRunning = false
                                            } else status = "Изменение отклонено. Осталось проверить: ${remaining.size}"
                                        }.onFailure { status = it.message ?: "Не удалось отклонить изменение" }
                                        busy = false
                                    }
                                }) { Text("Отклонить") }
                            }
                        }
                    }
                    }
                }

                if (undoAvailable) {
                    OutlinedButton(enabled = !busy && proposals.isEmpty(), onClick = {
                        busy = true
                        scope.launch {
                            runCatching { withContext(Dispatchers.IO) { agent.undoLastApplied() } }
                                .onSuccess { undone ->
                                    undoAvailable = agent.hasUndo()
                                    status = if (undone) "Последнее изменение отменено" else "Нет изменений для отмены"
                                }
                                .onFailure { status = it.message ?: "Не удалось отменить изменение" }
                            busy = false
                        }
                    }) { Text("Отменить последнее изменение") }
                }

                val tasks = runner.availableTasks()
                if (tasks.isNotEmpty()) {
                    Text("Тесты проекта", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        tasks.forEach { task -> OutlinedButton(enabled = !busy && proposals.isEmpty(), onClick = { pendingTest = task }) { Text(task.label) } }
                    }
                }
                if (testExit != null) {
                    Text("Код завершения: $testExit")
                    Text(testOutput, modifier = Modifier.fillMaxWidth().heightIn(max = 100.dp).verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall)
                }
                if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
            }
        }
    }

    pendingDeleteProvider?.let { id ->
        AlertDialog(
            onDismissRequest = { pendingDeleteProvider = null },
            title = { Text("Удалить провайдера?") },
            text = { Text("Профиль и сохранённый API-ключ будут удалены из защищённого хранилища.") },
            confirmButton = {
                TextButton(onClick = {
                    runCatching { vault.delete(id) }
                        .onSuccess {
                            profiles.removeAll { it.id == id }
                            agent.clearConversation()
                            proposals = emptyList()
                            if (providerId == id) {
                                providerId = profiles.firstOrNull()?.id.orEmpty()
                                model = ""
                                discoveredModels = emptyList()
                            }
                            status = "Провайдер удалён"
                        }
                        .onFailure { status = it.message ?: "Не удалось удалить провайдера" }
                    pendingDeleteProvider = null
                }) { Text("Удалить") }
            },
            dismissButton = { TextButton(onClick = { pendingDeleteProvider = null }) { Text("Отмена") } },
        )
    }

    pendingTest?.let { task ->
        AlertDialog(
            onDismissRequest = { pendingTest = null },
            title = { Text("Подтвердить запуск тестов?") },
            text = { Text("Запустить фиксированную команду ${task.command} в текущем проекте? Тайм-аут — 2 минуты.") },
            confirmButton = {
                TextButton(onClick = {
                    pendingTest = null; busy = true; testOutput = ""; testExit = null
                    scope.launch {
                        runCatching { runner.run(task) }
                            .onSuccess { testOutput = it.output; testExit = it.exitCode; status = if (it.timedOut) "Остановлено по тайм-ауту" else "Тесты завершены" }
                            .onFailure { status = it.message ?: "Не удалось запустить тесты" }
                        busy = false
                    }
                }) { Text("Запустить") }
            },
            dismissButton = { TextButton(onClick = { pendingTest = null }) { Text("Отмена") } },
        )
    }
}
