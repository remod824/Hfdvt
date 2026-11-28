#!/usr/bin/env bash
set -euo pipefail
ROOT="${1:?path to checked-out CodeAssist source required}"
APP="$ROOT/app/ide-android"
GRADLE="$APP/build.gradle.kts"
STRINGS="$APP/src/main/res/values/strings.xml"
RES="$APP/src/main/res"
python3 - "$GRADLE" "$STRINGS" "$RES" <<'PY'
from pathlib import Path
import sys
gradle, strings, res = map(Path, sys.argv[1:])
g = gradle.read_text()
g = g.replace('applicationId = "com.tyron.code"', 'applicationId = "com.nexadev.studio"')
g = g.replace('val DEFAULT_AI_PROXY_URL = "https://codeassist-ai-proxy.lucena-tyronscott.workers.dev"', 'val DEFAULT_AI_PROXY_URL = ""')
g = g.replace('val defaultSupabaseUrl = "https://lqlpkeummmmglikumotx.supabase.co"', 'val defaultSupabaseUrl = ""')
g = g.replace('?: "sb_publishable_5T14bUAG6fOGz47kwYzG7A_25dj3ap4"', '?: ""')
gradle.write_text(g)
strings.write_text(strings.read_text().replace('<string name="app_name">CodeAssist</string>', '<string name="app_name">NexaDev Studio</string>'))
(res / "values").mkdir(parents=True, exist_ok=True)
(res / "values" / "nexadev_colors.xml").write_text('''<?xml version="1.0" encoding="utf-8"?>\n<resources><color name="nexadev_icon_background">#0B0F19</color></resources>\n''')
(res / "drawable").mkdir(parents=True, exist_ok=True)
(res / "drawable" / "nexadev_launcher_foreground.xml").write_text('''<?xml version="1.0" encoding="utf-8"?>\n<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">\n<path android:fillColor="#A78BFA" android:pathData="M29,78 L29,30 L40,30 L68,62 L68,30 L80,30 L80,78 L69,78 L41,46 L41,78 Z"/>\n<path android:fillColor="#FFFFFF" android:fillAlpha="0.92" android:pathData="M29,22 L80,22 L80,27 L29,27 Z"/>\n</vector>\n''')
adaptive='''<?xml version="1.0" encoding="utf-8"?>\n<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n<background android:drawable="@color/nexadev_icon_background" />\n<foreground android:drawable="@drawable/nexadev_launcher_foreground" />\n<monochrome android:drawable="@drawable/nexadev_launcher_foreground" />\n</adaptive-icon>\n'''
for name in ("ic_launcher.xml","ic_launcher_round.xml"):
    (res / "mipmap-anydpi-v26" / name).write_text(adaptive)
print("Applied NexaDev branding and disabled upstream hosted endpoints.")
PY
