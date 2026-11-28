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
        text = text.replace("easyide.sample-agents", "easyide.nexadev-agent")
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
# Never present the upstream echo fallback as a working AI model.
send = target / "bin/send.sh"
send_text = send.read_text()
# Make the missing-provider state explicit; never claim an echo response is AI.
send_text = send_text.replace("echo agent:", "AI provider not configured:")
send_text = send_text.replace("Install the claude CLI in this environment, or set easyide.nexadev-agent.command, to talk to a model.", "Install a supported CLI or configure the NexaDev AI command in extension settings.")
send_text = send_text.replace('reply=$(sh -c "$AGENT_COMMAND" 2>&1)', 'reply=$(sh -c "$AGENT_COMMAND" 2>&1)\n  status=$?')
send_text = send_text.replace('reply=$(claude -p "$text" 2>&1)', 'reply=$(claude -p "$text" 2>&1)\n  status=$?')
send.write_text(send_text)
session = target / "bin/session.sh"
session_text = session.read_text().replace("agent=echo", "agent=not-configured").replace("&& agent=claude", "&& agent=claude")
session.write_text(session_text)
print("NexaDev application ID, label, adaptive launcher icon and NexaDev AI extension applied.")
PY
