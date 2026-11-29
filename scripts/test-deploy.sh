#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DEPLOY="$ROOT/extensions/nexadev.deploy/bin/deploy.sh"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
sh -n "$DEPLOY"
mkdir -p "$TMP/workspace/dist" "$TMP/fakebin"
printf '<html>ok</html>' > "$TMP/workspace/dist/index.html"
printf 'console.log("ok")' > "$TMP/workspace/dist/app.js"
printf 'TOKEN=must-not-export' > "$TMP/workspace/dist/.env"
printf 'private' > "$TMP/workspace/dist/signing-key.pem"
mkdir -p "$TMP/workspace/dist/node_modules"
printf 'excluded' > "$TMP/workspace/dist/node_modules/package.js"
cat > "$TMP/fakebin/npx" <<'SH'
#!/bin/sh
printf '%s\n' "$*" >> "$DEPLOY_LOG"
case "$*" in
  *"$VERCEL_TOKEN"*) echo "Vercel token leaked into argv" >&2; exit 91 ;;
  *"$CLOUDFLARE_API_TOKEN"*) echo "Cloudflare token leaked into argv" >&2; exit 92 ;;
esac
printf 'Authorization: Bearer %s\nVERCEL_TOKEN=%s\nCLOUDFLARE_API_TOKEN=%s\n' "${VERCEL_TOKEN:-}" "${VERCEL_TOKEN:-}" "${CLOUDFLARE_API_TOKEN:-}"
[ "${CLOUDFLARE_ACCOUNT_ID:-}" != "test-account" ] || :
SH
chmod +x "$TMP/fakebin/npx"
export HOME="$TMP/home"
mkdir -p "$HOME"
export DEPLOY_LOG="$TMP/npx.log"
export VERCEL_TOKEN="test-vercel-token"
export CLOUDFLARE_API_TOKEN="test-cloudflare-token"
export CLOUDFLARE_ACCOUNT_ID="test-account"
export PATH="$TMP/fakebin:$PATH"
cd "$TMP/workspace"
: > "$DEPLOY_LOG"
if sh "$DEPLOY" vercel preview dist "" "" "" >/dev/null 2>&1; then
  echo "deployment without explicit approval was accepted" >&2; exit 1
fi
test ! -s "$DEPLOY_LOG"
sh "$DEPLOY" vercel preview dist "" "" "DEPLOY PREVIEW" >/dev/null
grep -Fqx -- '--yes vercel deploy --yes dist' "$DEPLOY_LOG"
sh "$DEPLOY" vercel production dist "" "" "DEPLOY PRODUCTION" >/dev/null
grep -Fqx -- '--yes vercel deploy --prod --yes dist' "$DEPLOY_LOG"
sh "$DEPLOY" cloudflare preview dist nexadev-site preview "DEPLOY PREVIEW" >/dev/null
grep -Fqx -- '--yes wrangler pages deploy dist --project-name nexadev-site --branch preview --commit-dirty=true' "$DEPLOY_LOG"
sh "$DEPLOY" cloudflare production dist nexadev-site main "DEPLOY PRODUCTION" >/dev/null
grep -Fqx -- '--yes wrangler pages deploy dist --project-name nexadev-site --branch main --commit-dirty=true' "$DEPLOY_LOG"
if env -u CLOUDFLARE_API_TOKEN sh "$DEPLOY" cloudflare production dist nexadev-site main "DEPLOY PRODUCTION" >/dev/null 2>&1; then
  echo "Cloudflare deployment accepted without an API token" >&2; exit 1
fi
if env -u VERCEL_TOKEN sh "$DEPLOY" vercel preview dist "" "" "DEPLOY PREVIEW" >/dev/null 2>&1; then
  echo "Vercel deployment accepted without an API token" >&2; exit 1
fi
if sh "$DEPLOY" cloudflare production dist '../outside' main "DEPLOY PRODUCTION" >/dev/null 2>&1; then
  echo "invalid Cloudflare project name was accepted" >&2; exit 1
fi
if sh "$DEPLOY" vercel preview ../outside "" "" "DEPLOY PREVIEW" >/dev/null 2>&1; then
  echo "path traversal was accepted" >&2; exit 1
fi
ln -s "$TMP" "$TMP/workspace/escape"
if sh "$DEPLOY" vercel preview escape "" "" "DEPLOY PREVIEW" >/dev/null 2>&1; then
  echo "symlink escape was accepted" >&2; exit 1
fi
python3 -m py_compile "$ROOT/extensions/nexadev.deploy/bin/deploy_runner.py"
sh "$DEPLOY" vercel preview dist "" "" "DEPLOY PREVIEW" > "$TMP/redaction"
grep -q 'Authorization: Bearer \[REDACTED\]' "$TMP/redaction"
if grep -R "test-vercel-token\|test-cloudflare-token" "$HOME/.nexadev/deploy-logs"; then
  echo "Deployment token leaked into saved logs" >&2
  exit 1
fi
python3 "$ROOT/extensions/nexadev.deploy/bin/deploy_runner.py" list | grep -q 'deploy-'
python3 "$ROOT/extensions/nexadev.deploy/bin/deploy_runner.py" export-last exported-deploy.log
grep -q '\[REDACTED\]' exported-deploy.log
echo "Deployment confirmation, token argv protection, redacted log retention/export and workspace-boundary tests passed."

# Static artifact export: deterministic contents, secret filtering and workspace boundaries.
python3 "$ROOT/extensions/nexadev.deploy/bin/static_export.py" dist static-artifact.zip > "$TMP/static-export"
grep -q 'Exported 2 static build file(s)' "$TMP/static-export"
python3 - "$TMP/workspace/static-artifact.zip" <<'PYARTIFACT'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as archive:
    names = sorted(archive.namelist())
    assert names == ["app.js", "index.html"], names
    assert archive.read("index.html") == b"<html>ok</html>"
PYARTIFACT
if python3 "$ROOT/extensions/nexadev.deploy/bin/static_export.py" ../outside static-out.zip >/dev/null 2>&1; then
  echo "static artifact export accepted a source traversal" >&2; exit 1
fi
if python3 "$ROOT/extensions/nexadev.deploy/bin/static_export.py" dist ../outside.zip >/dev/null 2>&1; then
  echo "static artifact export accepted a destination traversal" >&2; exit 1
fi
if python3 "$ROOT/extensions/nexadev.deploy/bin/static_export.py" dist static-artifact.zip >/dev/null 2>&1; then
  echo "static artifact export overwrote an existing archive" >&2; exit 1
fi
mkdir -p dist/linked
ln -s "$TMP" dist/linked/outside
if python3 "$ROOT/extensions/nexadev.deploy/bin/static_export.py" dist symlink-artifact.zip >/dev/null 2>&1; then
  echo "static artifact export accepted a symlink" >&2; exit 1
fi
