package com.nexadev.studio.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.easyide.app.ui.kit.Kit
import dev.easyide.app.ui.kit.KitAction
import dev.easyide.app.ui.kit.KitButton
import dev.easyide.app.ui.kit.KitButtonStyle
import dev.easyide.app.ui.kit.KitDialog
import dev.easyide.app.ui.kit.KitField
import dev.easyide.app.ui.kit.KitGroup
import dev.easyide.app.ui.kit.KitProgress
import dev.easyide.app.ui.kit.KitTag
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
    val workspace = remember(projectRoot, context) {
        AiWorkspaceTools(projectRoot, File(context.noBackupFilesDir, "nexadev-ai-checkpoints"),
            File(context.noBackupFilesDir, "nexadev-ai-index"))
    }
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
    var inputPricePerMillion by remember { mutableStateOf("") }
    var outputPricePerMillion by remember { mutableStateOf("") }

    fun handle(result: AiCodingAgent.TurnResult) {
        when (result) {
            is AiCodingAgent.TurnResult.Reply -> {
                messages += "AI" to streamingText.ifBlank { result.text }
                streamingText = ""
                proposals = emptyList()
                if (result.promptTokens != null || result.completionTokens != null) {
                    val estimate = AiUsageCost.estimateUsd(
                        result.promptTokens, result.completionTokens,
                        AiUsageCost.parsePricePerMillion(inputPricePerMillion),
                        AiUsageCost.parsePricePerMillion(outputPricePerMillion),
                    )
                    status = buildString {
                        append("Токены: вход ${result.promptTokens ?: "—"}, выход ${result.completionTokens ?: "—"}")
                        if (estimate != null) append(" · оценка: $").append(String.format(java.util.Locale.US, "%.6f", estimate))
                    }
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

    val panelShape = RoundedCornerShape(Kit.radius.l)
    Dialog(
        onDismissRequest = {
            client.cancelCurrentRequest()
            onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(0.96f)
                .clip(panelShape)
                .background(Kit.colors.background)
                .border(Kit.hairline, Kit.colors.panelBorder, panelShape)
                .padding(Kit.space.m)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(Kit.space.s),
        ) {
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                BasicText("NexaDev AI", style = Kit.text.heading.copy(color = Kit.colors.plainText))
                KitButton("Закрыть", onClick = {
                    client.cancelCurrentRequest()
                    onDismiss()
                }, style = KitButtonStyle.Ghost)
            }
            BasicText("Провайдеры и модели", style = Kit.text.title.copy(color = Kit.colors.plainText))
            if (profiles.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(Kit.space.xs)) {
                    profiles.forEach { profile ->
                        KitTag(
                            text = profile.name.take(16),
                            selected = profile.id == providerId,
                            onClick = {
                                providerId = profile.id
                                newProviderId = profile.id
                                providerName = profile.name
                                baseUrl = profile.baseUrl
                                discoveredModels = emptyList()
                                model = ""
                            },
                        )
                    }
                }
            }
            KitGroup {
                Column(verticalArrangement = Arrangement.spacedBy(Kit.space.s), modifier = Modifier.padding(Kit.space.s)) {
                    KitField(newProviderId, { newProviderId = it }, label = "ID провайдера")
                    KitField(providerName, { providerName = it }, label = "Название")
                    KitField(baseUrl, { baseUrl = it }, label = "Base URL")
                    KitField(apiKey, { apiKey = it }, label = "API-ключ", visualTransformation = PasswordVisualTransformation())
                }
            }
            if (providerId.isNotBlank() && profiles.any { it.id == providerId }) {
                KitButton("Удалить выбранного провайдера", onClick = { pendingDeleteProvider = providerId },
                    style = KitButtonStyle.Danger)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Kit.space.s)) {
                KitButton("Сохранить", onClick = {
                    val id = newProviderId.trim().lowercase()
                    val saved = runCatching { vault.save(id, providerName, baseUrl, apiKey) }.getOrDefault(false)
                    if (saved) {
                        profiles.clear()
                        profiles.addAll(vault.profiles())
                        providerId = id
                        apiKey = ""
                        status = "Ключ сохранён в Android Keystore"
                    } else status = "Не удалось сохранить: проверьте ID, URL и ключ"
                })
                KitButton("Загрузить модели", enabled = providerId.isNotBlank() && !busy, style = KitButtonStyle.Secondary, onClick = {
                    val selected = profiles.firstOrNull { it.id == providerId } ?: return@KitButton
                    busy = true
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            val key = runCatching { vault.apiKeyFor(providerId) }.getOrNull().orEmpty()
                            if (key.isBlank()) Result.failure(IllegalStateException("Ключ провайдера недоступен"))
                            else client.discoverModels(selected.baseUrl, key)
                        }
                        discoveredModels = result.getOrElse { emptyList() }
                        if (discoveredModels.isNotEmpty() && model.isBlank()) model = discoveredModels.first()
                        status = if (discoveredModels.isEmpty()) result.exceptionOrNull()?.message ?: "Модели не найдены"
                            else "Найдено моделей: ${discoveredModels.size}"
                        busy = false
                    }
                })
            }
            if (discoveredModels.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(Kit.space.xs)) {
                    discoveredModels.take(4).forEach { item ->
                        KitTag(item.take(18), selected = model == item, onClick = { model = item })
                    }
                }
            }
            KitField(model, { model = it }, label = "Модель")
            BasicText("Оценка стоимости API (необязательно)", style = Kit.text.label.copy(color = Kit.colors.textMuted))
            KitField(inputPricePerMillion, { inputPricePerMillion = it }, label = "Вход: USD за 1 млн токенов")
            KitField(outputPricePerMillion, { outputPricePerMillion = it }, label = "Выход: USD за 1 млн токенов")
            BasicText("Укажите тарифы из прайса провайдера. Это расчёт по токенам, сообщённым моделью, а не списание.",
                style = Kit.text.caption.copy(color = Kit.colors.textMuted))
            BasicText("Чат", style = Kit.text.title.copy(color = Kit.colors.plainText))
            KitGroup {
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 70.dp, max = 210.dp)
                        .verticalScroll(rememberScrollState()).padding(Kit.space.s),
                    verticalArrangement = Arrangement.spacedBy(Kit.space.xs),
                ) {
                    messages.forEach { (who, message) ->
                        BasicText("$who: $message", style = Kit.text.body.copy(color = Kit.colors.plainText))
                    }
                    if (streamingText.isNotEmpty()) {
                        BasicText("AI: $streamingText", style = Kit.text.body.copy(color = Kit.colors.accent))
                    }
                    if (busy) {
                        Row(horizontalArrangement = Arrangement.spacedBy(Kit.space.s)) {
                            KitProgress(null)
                            BasicText("Выполняется запрос…", style = Kit.text.caption.copy(color = Kit.colors.textMuted))
                        }
                    }
                }
            }
            KitButton("Обновить индекс проекта", style = KitButtonStyle.Secondary,
                enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        val count = withContext(Dispatchers.IO) { workspace.refreshProjectIndex() }
                        status = "Индекс проекта обновлён: $count файлов"
                        busy = false
                    }
                })
            Row(horizontalArrangement = Arrangement.spacedBy(Kit.space.s), modifier = Modifier.fillMaxWidth()) {
                KitButton("Восстановить историю", style = KitButtonStyle.Secondary,
                    enabled = !busy && proposals.isEmpty() && providerId.isNotBlank() && model.isNotBlank(),
                    onClick = {
                        val restored = agent.restoreConversation(providerId, model)
                        if (restored != null) {
                            messages.clear()
                            messages.addAll(restored)
                            status = "История диалога восстановлена"
                        } else status = "Сохранённая история для этой модели не найдена"
                    })
                KitButton("Очистить историю", style = KitButtonStyle.Secondary,
                    enabled = !busy && proposals.isEmpty() && messages.isNotEmpty(), onClick = {
                        runCatching { agent.clearConversation() }
                            .onSuccess { messages.clear(); streamingText = ""; status = "История диалога очищена" }
                            .onFailure { status = it.message ?: "Не удалось очистить историю" }
                    })
            }
            KitField(prompt, { prompt = it }, label = "Задача для AI", singleLine = false,
                modifier = Modifier.fillMaxWidth().heightIn(min = 70.dp))
            KitButton("Отправить", enabled = !busy && proposals.isEmpty() && providerId.isNotBlank() &&
                model.isNotBlank() && prompt.isNotBlank(), modifier = Modifier.fillMaxWidth(), onClick = {
                val text = prompt.trim()
                prompt = ""
                messages += "Вы" to text
                streamingText = ""
                busy = true
                aiRequestRunning = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        agent.runTurnStreaming(providerId, model, text) { chunk ->
                            scope.launch { streamingText += chunk }
                        }
                    }
                    handle(result)
                    busy = false
                    aiRequestRunning = false
                }
            })
            if (aiRequestRunning) {
                KitButton("Отменить запрос", style = KitButtonStyle.Secondary, modifier = Modifier.fillMaxWidth(), onClick = {
                    client.cancelCurrentRequest()
                    status = "Отправка запроса остановлена"
                })
            }

            if (proposals.isNotEmpty()) {
                BasicText("Проверка изменений (${proposals.size} файлов)", style = Kit.text.title.copy(color = Kit.colors.plainText))
                BasicText("Каждый файл применяется отдельно. AI продолжит работу после решения по всем файлам.",
                    style = Kit.text.caption.copy(color = Kit.colors.textMuted))
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(Kit.space.s),
                ) {
                    proposals.forEach { change ->
                        KitGroup {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(Kit.space.s),
                                verticalArrangement = Arrangement.spacedBy(Kit.space.xs),
                            ) {
                                BasicText(change.path, style = Kit.text.title.copy(color = Kit.colors.plainText))
                                BasicText(if (change.created) "Новый файл" else "Изменение существующего файла",
                                    style = Kit.text.label.copy(color = Kit.colors.textMuted))
                                BasicText(change.diff, style = Kit.text.monoSmall.copy(color = Kit.colors.plainText))
                                Row(horizontalArrangement = Arrangement.spacedBy(Kit.space.s)) {
                                    KitButton("Применить", enabled = !busy, onClick = {
                                        busy = true
                                        scope.launch {
                                            val result = withContext(Dispatchers.IO) {
                                                runCatching { agent.reviewProposal(change.id, true) }
                                            }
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
                                    })
                                    KitButton("Отклонить", enabled = !busy, style = KitButtonStyle.Secondary, onClick = {
                                        busy = true
                                        scope.launch {
                                            val result = withContext(Dispatchers.IO) {
                                                runCatching { agent.reviewProposal(change.id, false) }
                                            }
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
                                    })
                                }
                            }
                        }
                    }
                }
            }

            if (undoAvailable) {
                KitButton("Отменить последнее изменение", style = KitButtonStyle.Secondary,
                    enabled = !busy && proposals.isEmpty(), onClick = {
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
                    })
            }

            val tasks = runner.availableTasks()
            if (tasks.isNotEmpty()) {
                BasicText("Тесты проекта", style = Kit.text.title.copy(color = Kit.colors.plainText))
                Row(horizontalArrangement = Arrangement.spacedBy(Kit.space.xs)) {
                    tasks.forEach { task ->
                        KitTag(task.label, onClick = { if (!busy && proposals.isEmpty()) pendingTest = task })
                    }
                }
            }
            if (testExit != null) {
                BasicText("Код завершения: $testExit", style = Kit.text.caption.copy(color = Kit.colors.textMuted))
                BasicText(testOutput, modifier = Modifier.fillMaxWidth().heightIn(max = 100.dp)
                    .verticalScroll(rememberScrollState()), style = Kit.text.monoSmall.copy(color = Kit.colors.plainText))
            }
            if (status.isNotBlank()) {
                BasicText(status, style = Kit.text.caption.copy(color = Kit.colors.textMuted))
            }
        }
    }

    pendingDeleteProvider?.let { id ->
        KitDialog(
            title = "Удалить провайдера?",
            onDismiss = { pendingDeleteProvider = null },
            confirm = KitAction("Удалить") {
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
            },
            dismiss = KitAction("Отмена") { pendingDeleteProvider = null },
            content = {
                BasicText("Профиль и сохранённый API-ключ будут удалены из защищённого хранилища.",
                    style = Kit.text.body.copy(color = Kit.colors.plainText))
            },
        )
    }

    pendingTest?.let { task ->
        KitDialog(
            title = "Подтвердить запуск тестов?",
            onDismiss = { pendingTest = null },
            confirm = KitAction("Запустить") {
                pendingTest = null
                busy = true
                testOutput = ""
                testExit = null
                scope.launch {
                    runCatching { runner.run(task) }
                        .onSuccess {
                            testOutput = it.output
                            testExit = it.exitCode
                            status = if (it.timedOut) "Остановлено по тайм-ауту" else "Тесты завершены"
                        }
                        .onFailure { status = it.message ?: "Не удалось запустить тесты" }
                    busy = false
                }
            },
            dismiss = KitAction("Отмена") { pendingTest = null },
            content = {
                BasicText("Запустить фиксированную команду ${task.command} в текущем проекте? Тайм-аут — 2 минуты.",
                    style = Kit.text.body.copy(color = Kit.colors.plainText))
            },
        )
    }
}
