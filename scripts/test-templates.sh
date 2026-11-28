#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
GEN="$ROOT/extensions/nexadev.templates/bin/create.sh"
AI_INIT="$ROOT/extensions/nexadev.templates/bin/init-ai.sh"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TMP/fakebin"
cat > "$TMP/fakebin/npm" <<'SH'
#!/bin/sh
case "$1 $2" in
  "create vite@latest") mkdir -p "$3" ;;
  "init -y") printf '{"name":"test"}\n' > package.json ;;
  "install express") : ;;
  "install --prefix") test -d "$3" ;;
  "pkg set") : ;;
  *) echo "unexpected npm invocation: $*" >&2; exit 90 ;;
esac
SH
cat > "$TMP/fakebin/npx" <<'SH'
#!/bin/sh
case "$2" in
  "create-next-app@latest") mkdir -p "$3" ;;
  "@nestjs/cli") [ "$3" = "new" ] && mkdir -p "$4" ;;
  *) echo "unexpected npx invocation: $*" >&2; exit 91 ;;
esac
SH
cat > "$TMP/fakebin/go" <<'SH'
#!/bin/sh
case "$1 $2" in
  "mod init") printf 'module %s\n' "$3" > go.mod ;;
  "gofmt -w") : ;;
  *) echo "unexpected go invocation: $*" >&2; exit 92 ;;
esac
SH
chmod +x "$TMP/fakebin/"*
export PATH="$TMP/fakebin:$PATH"
cd "$TMP"
for kind in html react vue svelte next express nest go; do
  sh "$GEN" "$kind" "test-$kind"
  test -d "test-$kind"
done
test -f test-html/index.html
test -f test-html/style.css
test -f test-html/app.js
test -f test-express/src/index.js
test -f test-go/main.go
test -f test-go/go.mod
sh -n "$AI_INIT"
mkdir ai-config
cd ai-config
sh "$AI_INIT" > "$TMP/ai-init.log"
test -f AGENTS.md
test -f .claude/skills/nexadev-project/SKILL.md
test -f .mcp.json.example
if sh "$AI_INIT" >/dev/null 2>&1; then
  echo "AI config initializer overwrote existing files" >&2
  exit 1
fi
cd "$TMP"
if sh "$GEN" html ../escape >/dev/null 2>&1; then
  echo "path traversal input was accepted" >&2
  exit 1
fi
if sh "$GEN" html test-html >/dev/null 2>&1; then
  echo "existing target was overwritten" >&2
  exit 1
fi
echo "All eight template launchers and the AI project scaffold passed isolated smoke tests."
