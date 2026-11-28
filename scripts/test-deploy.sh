#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DEPLOY="$ROOT/extensions/nexadev.deploy/bin/deploy.sh"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
sh -n "$DEPLOY"
mkdir -p "$TMP/workspace/dist" "$TMP/fakebin"
cat > "$TMP/fakebin/npx" <<'SH'
#!/bin/sh
printf '%s\n' "$*" >> "$DEPLOY_LOG"
SH
chmod +x "$TMP/fakebin/npx"
export DEPLOY_LOG="$TMP/npx.log"
export PATH="$TMP/fakebin:$PATH"
cd "$TMP/workspace"
: > "$DEPLOY_LOG"
if sh "$DEPLOY" vercel preview dist "" "" "" >/dev/null 2>&1; then
  echo "deployment without explicit approval was accepted" >&2
  exit 1
fi
test ! -s "$DEPLOY_LOG"
sh "$DEPLOY" vercel preview dist "" "" "DEPLOY PREVIEW" >/dev/null
grep -q '^--yes vercel deploy --yes dist$' "$DEPLOY_LOG"
sh "$DEPLOY" vercel production dist "" "" "DEPLOY PRODUCTION" >/dev/null
grep -q '^--yes vercel deploy --prod --yes dist$' "$DEPLOY_LOG"
sh "$DEPLOY" cloudflare preview dist nexadev-site preview "DEPLOY PREVIEW" >/dev/null
grep -q '^--yes wrangler pages deploy dist --project-name nexadev-site --branch preview$' "$DEPLOY_LOG"
if sh "$DEPLOY" cloudflare production dist '../outside' main "DEPLOY PRODUCTION" >/dev/null 2>&1; then
  echo "invalid Cloudflare project name was accepted" >&2
  exit 1
fi
if sh "$DEPLOY" vercel preview ../outside "" "" "DEPLOY PREVIEW" >/dev/null 2>&1; then
  echo "path traversal was accepted" >&2
  exit 1
fi
ln -s "$TMP" "$TMP/workspace/escape"
if sh "$DEPLOY" vercel preview escape "" "" "DEPLOY PREVIEW" >/dev/null 2>&1; then
  echo "symlink escape was accepted" >&2
  exit 1
fi
echo "Deployment confirmation, provider command and workspace-boundary tests passed."
