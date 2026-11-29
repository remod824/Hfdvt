#!/usr/bin/env bash
set -euo pipefail
ROOT="${1:?path to checked-out easyIDE source required}"
APP="$ROOT/services/mobile/app"
GRADLE="$APP/build.gradle.kts"
STRINGS="$APP/src/main/res/values/strings.xml"
RES="$APP/src/main/res"

python3 - "$GRADLE" "$STRINGS" "$RES" <<'PY'
from pathlib import Path
import sys
gradle, strings, res = map(Path, sys.argv[1:])
APP = gradle.parent
g = gradle.read_text()
old = 'applicationId = (project.findProperty("easyide.applicationId") as String?) ?: "dev.easyide.app"'
new = 'applicationId = (project.findProperty("nexadev.applicationId") as String?) ?: "com.nexadev.studio"'
if old not in g:
    raise SystemExit("Could not locate upstream applicationId declaration; refusing unsafe partial branding.")
g = g.replace(old, new)
gradle.write_text(g)

s = strings.read_text()
if '<string name="app_name">easyIDE</string>' not in s:
    raise SystemExit("Could not locate upstream app label; refusing unsafe partial branding.")
strings.write_text(s.replace('<string name="app_name">easyIDE</string>', '<string name="app_name">NexaDev Studio</string>'))

(res / "values").mkdir(parents=True, exist_ok=True)
(res / "values" / "nexadev_icon_colors.xml").write_text('''<?xml version="1.0" encoding="utf-8"?>
<resources><color name="nexadev_icon_background">#0B0F19</color></resources>
''')
(res / "drawable").mkdir(parents=True, exist_ok=True)
(res / "drawable" / "nexadev_icon_foreground.xml").write_text('''<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp" android:height="108dp"
    android:viewportWidth="108" android:viewportHeight="108">
    <path android:fillColor="#A78BFA"
        android:pathData="M25,80 L25,28 L37,28 L71,65 L71,28 L83,28 L83,80 L71,80 L37,43 L37,80 Z"/>
</vector>
''')
adaptive = '''<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/nexadev_icon_background" />
    <foreground android:drawable="@drawable/nexadev_icon_foreground" />
    <monochrome android:drawable="@drawable/nexadev_icon_foreground" />
</adaptive-icon>
'''
for name in ("ic_launcher.xml", "ic_launcher_round.xml"):
    p = res / "mipmap-anydpi-v26" / name
    if not p.exists():
        raise SystemExit(f"Missing expected adaptive icon resource: {p}")
    p.write_text(adaptive)
# Add a Go toolchain preset so the Go project template has a supported environment.
images = APP / "src/main/java/dev/easyide/app/data/SandboxImages.kt"
images_text = images.read_text()
python_preset = '''        SandboxImage(
            id = "ubuntu-24.04-python",
            label = "Ubuntu + Python",
            description = "Python 3 with pip and venv, plus git.",
            rootfsByAbi = UBUNTU_2404,
            setupCommands = setupFor("python3", "python3-pip", "python3-venv"),
        ),
'''
go_preset = python_preset + '''        SandboxImage(
            id = "ubuntu-24.04-go",
            label = "Ubuntu + Go",
            description = "Go toolchain with git for Go projects.",
            rootfsByAbi = UBUNTU_2404,
            setupCommands = setupFor("golang-go"),
        ),
'''
if python_preset not in images_text:
    raise SystemExit("Could not locate Python environment preset; refusing unsafe Go preset patch.")
images.write_text(images_text.replace(python_preset, go_preset, 1))
# Install the upstream agent sample as a first-class, clearly branded NexaDev extension.
# It remains provider-neutral: the user must install/configure an actual CLI or command.
from shutil import copytree
sample = APP / "src/main/assets/extension-samples/easyide.sample-agents"
target = APP / "src/main/assets/extension-samples/nexadev.nexadev-agent"
if not sample.is_dir():
    raise SystemExit(f"Missing upstream agent extension sample: {sample}")
if target.exists():
    raise SystemExit(f"Refusing to overwrite existing NexaDev agent extension: {target}")
copytree(sample, target)
for file in target.rglob("*"):
    if file.is_file():
        try:
            text = file.read_text()
        except UnicodeDecodeError:
            continue
        text = text.replace("easyide.sample-agents", "nexadev.nexadev-agent")
        text = text.replace("Agents (sample)", "NexaDev AI")
        text = text.replace("sample-agents", "nexadev-agent")
        text = text.replace('"publisher": "easyide"', '"publisher": "nexadev"')
        text = text.replace("claude CLI when the environment has it, otherwise a documented echo agent", "configured command-line AI agent")
        file.write_text(text)
# Package NexaDev's starter-project extension alongside the branded AI extension.
templates_source = Path("extensions/nexadev.templates")
templates_target = APP / "src/main/assets/extension-samples/nexadev.templates"
if not templates_source.is_dir():
    raise SystemExit(f"Missing NexaDev templates source: {templates_source}")
if templates_target.exists():
    raise SystemExit(f"Refusing to overwrite existing templates extension: {templates_target}")
copytree(templates_source, templates_target)
# Package the first API workbench and preview process manager as opt-in sample extensions.
for extension in ("nexadev.api-workbench", "nexadev.deploy", "nexadev.preview-manager", "nexadev.skills", "nexadev.mcp-registry"):
    source = Path("extensions") / extension
    destination = APP / "src/main/assets/extension-samples" / extension
    if not source.is_dir():
        raise SystemExit(f"Missing NexaDev extension source: {source}")
    if destination.exists():
        raise SystemExit(f"Refusing to overwrite existing extension: {destination}")
    copytree(source, destination)
# Never present the upstream echo fallback as a working AI model.
send = target / "bin/send.sh"
send_text = send.read_text()
# Make the missing-provider state explicit; never claim an echo response is AI.
send_text = send_text.replace("echo agent:", "AI provider not configured:")
send_text = send_text.replace("Install the claude CLI in this environment, or set nexadev.nexadev-agent.command, to talk to a model.", "Install a supported CLI or configure the NexaDev AI command in extension settings.")
send_text = send_text.replace('reply=$(sh -c "$AGENT_COMMAND" 2>&1)', 'reply=$(sh -c "$AGENT_COMMAND" 2>&1)\n  status=$?')
send_text = send_text.replace('reply=$(claude -p "$text" 2>&1)', 'reply=$(claude -p "$text" 2>&1)\n  status=$?')
send_text = send_text.replace(
    """else
  reply=$(printf 'AI provider not configured: %s\\n(Install a supported CLI or configure the NexaDev AI command in extension settings.)' "$text")
fi
status=$?""",
    """else
  reply="No AI provider is configured. Install a supported CLI or configure the NexaDev AI command in extension settings."
  status=127
fi"""
)
send_text = send_text.replace("otherwise the echo agent below", "otherwise reports that no AI provider is configured")
send_text = send_text.replace("else to a documented **echo agent** that repeats", "else reports that no provider is configured")
send_text = send_text.replace("else the echo agent.", "else reports that no provider is configured.")

send.write_text(send_text)
session = target / "bin/session.sh"

# Keep upstream's sample-pack acceptance test aligned with the two additional opt-in samples.
sample_test = APP / "src/test/java/dev/easyide/app/extensions/SamplePacksTest.kt"
if not sample_test.is_file():
    raise SystemExit(f"Missing sample-pack test: {sample_test}")
test_text = sample_test.read_text()
old_ids = 'assertEquals(listOf("easyide.sample-agents", "easyide.sample-chat", "easyide.sample-docker"), samples.map { it.id })'
new_ids = 'assertEquals(listOf("easyide.sample-agents", "easyide.sample-chat", "easyide.sample-docker", "nexadev.api-workbench", "nexadev.deploy", "nexadev.mcp-registry", "nexadev.nexadev-agent", "nexadev.preview-manager", "nexadev.skills", "nexadev.templates"), samples.map { it.id })'
old_names = 'assertEquals(listOf("Agents (sample)", "Chat (sample)", "Docker (sample)"), samples.map { it.name })'
new_names = 'assertEquals(listOf("Agents (sample)", "Chat (sample)", "Docker (sample)", "NexaDev API Workbench", "NexaDev Deploy", "NexaDev MCP Registry", "NexaDev AI", "NexaDev Preview Server Manager", "NexaDev Skills Manager", "NexaDev Project Templates"), samples.map { it.name })'
if old_ids not in test_text or old_names not in test_text:
    raise SystemExit("Upstream sample-pack test changed; refusing to silently skip acceptance coverage.")
test_text = test_text.replace(old_ids, new_ids).replace(old_names, new_names)
# The file auto-save settings are part of EditorSettingsSchema.all and therefore
# must be represented in the exact schema-coverage assertion.
editor_test = APP / "src/test/java/dev/easyide/app/data/settings/EditorSettingsSchemaTest.kt"
if not editor_test.is_file():
    raise SystemExit(f"Missing editor settings schema test: {editor_test}")
editor_text = editor_test.read_text()
old_editor_keys = '                "editor.scrollbar.vertical", "editor.wordWrap",'
new_editor_keys = '                "editor.scrollbar.vertical", "editor.wordWrap", "files.autoSave", "files.autoSaveDelay",'
if old_editor_keys not in editor_text:
    raise SystemExit("Editor settings schema test changed; refusing to skip its coverage assertion.")
editor_test.write_text(editor_text.replace(old_editor_keys, new_editor_keys, 1))
needle_test = "    @Test fun `each pack validates clean with the capabilities it needs and no more`() {"
extra_test = """    @Test fun `NexaDev sample packs validate as ordinary opt-in extensions`() {
        assertEquals("nexadev.api-workbench", load("nexadev.api-workbench").id.value)
        assertEquals("nexadev.deploy", load("nexadev.deploy").id.value)
        assertEquals("nexadev.nexadev-agent", load("nexadev.nexadev-agent").id.value)
        assertEquals("nexadev.preview-manager", load("nexadev.preview-manager").id.value)
        assertEquals("nexadev.skills", load("nexadev.skills").id.value)
        assertEquals("nexadev.mcp-registry", load("nexadev.mcp-registry").id.value)
        assertEquals("nexadev.templates", load("nexadev.templates").id.value)
    }

"""
if needle_test not in test_text:
    raise SystemExit("Could not locate sample-pack validation test insertion point.")
test_text = test_text.replace(needle_test, extra_test + needle_test)
sample_test.write_text(test_text)

session_text = session.read_text().replace("agent=echo", "agent=not-configured").replace("&& agent=claude", "&& agent=claude")
session.write_text(session_text)
# Package the embedded localhost WebView preview panel.
preview_source = Path("native/app/src/main/java/com/nexadev/studio/preview/PreviewPanel.kt")
preview_target = APP / "src/main/java/com/nexadev/studio/preview"
if not preview_source.is_file():
    raise SystemExit(f"Missing native preview panel source: {preview_source}")
preview_target.mkdir(parents=True, exist_ok=True)
preview_destination = preview_target / "PreviewPanel.kt"
if preview_destination.exists():
    raise SystemExit(f"Refusing to overwrite native preview panel: {preview_destination}")
preview_destination.write_text(preview_source.read_text())
preview_test_source = Path("native/app/src/test/java/com/nexadev/studio/preview/PreviewPanelTest.kt")
preview_test_target = APP / "src/test/java/com/nexadev/studio/preview"
if not preview_test_source.is_file():
    raise SystemExit(f"Missing native preview panel tests: {preview_test_source}")
preview_test_target.mkdir(parents=True, exist_ok=True)
preview_test_destination = preview_test_target / "PreviewPanelTest.kt"
if preview_test_destination.exists():
    raise SystemExit(f"Refusing to overwrite preview tests: {preview_test_destination}")
preview_test_destination.write_text(preview_test_source.read_text())

# Permit cleartext HTTP only for the loopback host used by local previews.
xml_dir = res / "xml"
xml_dir.mkdir(parents=True, exist_ok=True)
(xml_dir / "nexadev_network_security.xml").write_text('''<?xml version="1.0" encoding="utf-8"?>
<network-security-config>
    <base-config cleartextTrafficPermitted="false" />
    <domain-config cleartextTrafficPermitted="true">
        <domain includeSubdomains="false">localhost</domain>
    </domain-config>
</network-security-config>
''')
manifest = APP / "src/main/AndroidManifest.xml"
manifest_text = manifest.read_text()
if "android:networkSecurityConfig=" not in manifest_text:
    needle = '        android:allowBackup="false"'
    if needle not in manifest_text:
        raise SystemExit("Could not locate application manifest attributes for local preview network policy.")
    manifest_text = manifest_text.replace(
        needle,
        needle + '\n        android:networkSecurityConfig="@xml/nexadev_network_security"',
        1,
    )
manifest.write_text(manifest_text)

# Add the native AI provider layer: encrypted credentials and OpenAI-compatible transport.
ai_source = Path("native/app/src/main/java/com/nexadev/studio/ai")
ai_target = APP / "src/main/java/com/nexadev/studio/ai"
if not ai_source.is_dir():
    raise SystemExit(f"Missing native AI provider source: {ai_source}")
ai_target.mkdir(parents=True, exist_ok=True)
for source in sorted(ai_source.glob("*.kt")):
    destination = ai_target / source.name
    if destination.exists():
        raise SystemExit(f"Refusing to overwrite existing native AI source: {destination}")
    destination.write_text(source.read_text())
if {p.name for p in ai_source.glob("*.kt")} != {"AiProviderVault.kt", "AiProviderClient.kt", "AiWorkspaceTools.kt", "AiCodingAgent.kt", "AiCommandRunner.kt", "AiConversationStore.kt", "AiChatPanel.kt"}:
    raise SystemExit("Native AI provider source set is incomplete or unexpected.")
ai_test_source = Path("native/app/src/test/java/com/nexadev/studio/ai")
ai_test_target = APP / "src/test/java/com/nexadev/studio/ai"
if not ai_test_source.is_dir():
    raise SystemExit(f"Missing native AI provider tests: {ai_test_source}")
ai_test_target.mkdir(parents=True, exist_ok=True)
for source in sorted(ai_test_source.glob("*Test.kt")):
    destination = ai_test_target / source.name
    if destination.exists():
        raise SystemExit(f"Refusing to overwrite existing native AI test: {destination}")
    destination.write_text(source.read_text())

# Wire the native AI services and chat panel into the real Android workspace screen.
container = APP / "src/main/java/dev/easyide/app/AppContainer.kt"
container_text = container.read_text()
if "import com.nexadev.studio.ai.AiProviderVault" not in container_text:
    container_text = container_text.replace("import dev.easyide.app.ui.screens.demo.DemoHandoff", "import com.nexadev.studio.ai.AiProviderVault\nimport dev.easyide.app.ui.screens.demo.DemoHandoff", 1)
if "val aiProviderVault = AiProviderVault(appContext)" not in container_text:
    marker = "    val appContext: Context = context.applicationContext"
    if marker not in container_text:
        raise SystemExit("Could not locate AppContainer application context for AI vault wiring.")
    container_text = container_text.replace(marker, marker + "\n\n    val aiProviderVault = AiProviderVault(appContext)", 1)
container.write_text(container_text)

workspace_screen = APP / "src/main/java/dev/easyide/app/ui/screens/workspace/WorkspaceScreen.kt"
screen_text = workspace_screen.read_text()
for import_line in (
    "import com.nexadev.studio.ai.AiChatPanel",
    "import com.nexadev.studio.ai.AiProviderVault",
    "import com.nexadev.studio.preview.PreviewPanel",
    "import androidx.compose.foundation.layout.Arrangement",
    "import androidx.compose.foundation.layout.Row",
    "import dev.easyide.sandbox.LinuxEnvironment",
    "import java.io.File",
    "import dev.easyide.app.ui.kit.KitButton",
    "import androidx.compose.ui.unit.dp",
):
    if import_line not in screen_text.splitlines():
        screen_text = screen_text.replace("import androidx.compose.foundation.background", import_line + "\nimport androidx.compose.foundation.background", 1)
old_signature = """    onCloseProject: () -> Unit,
    modifier: Modifier = Modifier,"""
new_signature = """    onCloseProject: () -> Unit,
    aiProviderVault: AiProviderVault,
    aiWorkspaceRoot: File,
    aiEnvironmentId: String,
    aiLinuxEnvironment: LinuxEnvironment,
    modifier: Modifier = Modifier,"""
if old_signature in screen_text:
    screen_text = screen_text.replace(old_signature, new_signature, 1)
elif "aiProviderVault: AiProviderVault" not in screen_text:
    raise SystemExit("Could not patch WorkspaceScreen parameter list.")
if "var aiChatOpen by rememberSaveable" not in screen_text:
    marker = "    var presetsOpen by remember { mutableStateOf(false) }"
    if marker not in screen_text:
        raise SystemExit("Could not locate WorkspaceScreen overlay state.")
    screen_text = screen_text.replace(marker, marker + "\n    var aiChatOpen by rememberSaveable { mutableStateOf(false) }\n    var previewOpen by rememberSaveable { mutableStateOf(false) }", 1)
if "AiChatPanel(" not in screen_text:
    marker = "        SnackbarHost(\n            hostState = snackbarHostState,"
    overlay = """        Row(
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            KitButton("AI", onClick = { aiChatOpen = true })
            KitButton("Web", onClick = { previewOpen = true })
        }
        if (aiChatOpen) {
            AiChatPanel(
                vault = aiProviderVault,
                projectRoot = aiWorkspaceRoot,
                environmentId = aiEnvironmentId,
                linux = aiLinuxEnvironment,
                onDismiss = { aiChatOpen = false },
            )
        }
        if (previewOpen) {
            PreviewPanel(onDismiss = { previewOpen = false })
        }

"""
    if marker not in screen_text:
        raise SystemExit("Could not locate WorkspaceScreen snackbar overlay insertion point.")
    screen_text = screen_text.replace(marker, overlay + marker, 1)
workspace_screen.write_text(screen_text)

nav = APP / "src/main/java/dev/easyide/app/ui/navigation/AppNavHost.kt"
nav_text = nav.read_text()
marker = """                onCloseProject = { container.workspaces.close(projectId) },
                editing = workspaceViewModel.editing,"""
replacement = """                onCloseProject = { container.workspaces.close(projectId) },
                aiProviderVault = container.aiProviderVault,
                aiWorkspaceRoot = container.projectFiles.projectRoot(projectId),
                aiEnvironmentId = environmentId,
                aiLinuxEnvironment = container.linuxEnvironment,
                editing = workspaceViewModel.editing,"""
if marker in nav_text:
    nav_text = nav_text.replace(marker, replacement, 1)
elif "aiProviderVault = container.aiProviderVault" not in nav_text:
    raise SystemExit("Could not wire AI dependencies into the workspace navigation route.")
nav.write_text(nav_text)

# Add a JVM org.json implementation for local unit tests. Android's mockable
# platform stubs throw "Method ... not mocked" when AI transport tests parse JSON.
app_build = APP / "build.gradle.kts"
app_build_text = app_build.read_text()
json_test_dependency = '    testImplementation("org.json:json:20240303")'
if json_test_dependency not in app_build_text:
    marker = "    testImplementation(libs.junit)"
    if marker not in app_build_text:
        raise SystemExit("Could not locate app unit-test dependencies for org.json.")
    app_build_text = app_build_text.replace(marker, marker + "\n" + json_test_dependency, 1)
    app_build.write_text(app_build_text)

# Fix the pinned upstream Compose lint issue in DiagnosticsScreen: resolve the
# export filename as a Compose string resource instead of querying LocalContext.
diagnostics = APP / "src/main/java/dev/easyide/app/ui/screens/diagnostics/DiagnosticsScreen.kt"
if not diagnostics.is_file():
    raise SystemExit(f"Missing diagnostics screen: {diagnostics}")
diagnostics_text = diagnostics.read_text()
old_export = '    val scope = rememberCoroutineScope()\\n\\n    LaunchedEffect(viewModel)'
new_export = '    val scope = rememberCoroutineScope()\\n    val exportFileName = stringResource(R.string.diag_export_file_name, LocalDate.now())\\n\\n    LaunchedEffect(viewModel)'
if old_export not in diagnostics_text:
    raise SystemExit("Could not locate diagnostics Compose resource insertion point.")
diagnostics_text = diagnostics_text.replace(old_export, new_export, 1)
old_callback = 'onExport = { exportLauncher.launch(context.getString(R.string.diag_export_file_name, LocalDate.now())) },'
new_callback = 'onExport = { exportLauncher.launch(exportFileName) },'
if old_callback not in diagnostics_text:
    raise SystemExit("Could not locate diagnostics export callback.")
diagnostics_text = diagnostics_text.replace(old_callback, new_callback, 1)
diagnostics.write_text(diagnostics_text)

# Fix the pinned upstream Compose lint issue in DiagnosticsScreen: resolve the
# export filename as a Compose string resource instead of querying LocalContext.
diagnostics = APP / "src/main/java/dev/easyide/app/ui/screens/diagnostics/DiagnosticsScreen.kt"
if not diagnostics.is_file():
    raise SystemExit(f"Missing diagnostics screen: {diagnostics}")
diagnostics_text = diagnostics.read_text()
old_export = '    val scope = rememberCoroutineScope()\n\n    LaunchedEffect(viewModel)'
new_export = '    val scope = rememberCoroutineScope()\n    val exportFileName = stringResource(R.string.diag_export_file_name, LocalDate.now())\n\n    LaunchedEffect(viewModel)'
if old_export not in diagnostics_text:
    raise SystemExit("Could not locate diagnostics Compose resource insertion point.")
diagnostics_text = diagnostics_text.replace(old_export, new_export, 1)
old_callback = 'onExport = { exportLauncher.launch(context.getString(R.string.diag_export_file_name, LocalDate.now())) },'
new_callback = 'onExport = { exportLauncher.launch(exportFileName) },'
if old_callback not in diagnostics_text:
    raise SystemExit("Could not locate diagnostics export callback.")
diagnostics_text = diagnostics_text.replace(old_callback, new_callback, 1)
diagnostics.write_text(diagnostics_text)

# Fix the pinned upstream Compose lint issue in its golden test fixture.
golden_test = APP / "src/test/java/dev/easyide/app/ui/screens/workspace/golden/WorkspaceGoldenTest.kt"
if golden_test.is_file():
    golden_text = golden_test.read_text()
    golden_text = golden_text.replace("focus = FocusRequester(),", "focus = remember { FocusRequester() },", 1)
    if "import androidx.compose.runtime.remember" not in golden_text:
        needle = "import androidx.compose.ui.focus.FocusRequester"
        if needle not in golden_text:
            raise SystemExit("Could not locate FocusRequester import in workspace golden test.")
        golden_text = golden_text.replace(needle, "import androidx.compose.runtime.remember\n" + needle, 1)
    golden_test.write_text(golden_text)

print("NexaDev branding, integrated AI chat, project templates and acceptance tests applied.")
PY
