#!/bin/sh
# Deployment is intentionally opt-in and requires a separate exact confirmation.
set -eu
provider=${1:-}
mode=${2:-}
directory=${3:-}
project=${4:-}
branch=${5:-}
confirmation=${6:-}
case "$directory" in
  ""|/*|..|../*|*/../*|*/..|*\\*) echo "Build directory must be a relative path inside the workspace." >&2; exit 2 ;;
esac
[ -d "$directory" ] || { echo "Build output directory does not exist: $directory" >&2; exit 2; }
workspace=$(pwd -P)
resolved=$(cd "$directory" && pwd -P) || { echo "Cannot resolve build output directory." >&2; exit 2; }
case "$resolved" in "$workspace"|"$workspace"/*) ;; *) echo "Build output directory resolves outside the workspace." >&2; exit 2 ;; esac
case "$mode:$confirmation" in
  preview:"DEPLOY PREVIEW") ;;
  production:"DEPLOY PRODUCTION") ;;
  *) echo "Deployment not approved. Type the exact confirmation phrase shown by the command." >&2; exit 3 ;;
esac
case "$provider:$mode" in
  vercel:preview|vercel:production)
    command -v npx >/dev/null 2>&1 || { echo "Node.js/npm is required." >&2; exit 4; }
    [ -n "${VERCEL_TOKEN:-}" ] || { echo "VERCEL_TOKEN is required; configure it in the host's protected environment settings. Interactive CLI login is disabled." >&2; exit 5; }
    case "$mode" in
      preview) echo "Deploying $directory to a Vercel preview environment..."; VERCEL_TOKEN="$VERCEL_TOKEN" npx --yes vercel deploy --yes "$directory" ;;
      production) echo "Deploying $directory to Vercel production..."; VERCEL_TOKEN="$VERCEL_TOKEN" npx --yes vercel deploy --prod --yes "$directory" ;;
    esac
    ;;
  cloudflare:preview|cloudflare:production)
    command -v npx >/dev/null 2>&1 || { echo "Node.js/npm is required." >&2; exit 4; }
    [ -n "${CLOUDFLARE_API_TOKEN:-}" ] || { echo "CLOUDFLARE_API_TOKEN is required; configure it in the host's protected environment settings. Interactive CLI login is disabled." >&2; exit 5; }
    [ -n "${CLOUDFLARE_ACCOUNT_ID:-}" ] || { echo "CLOUDFLARE_ACCOUNT_ID is required; configure it in the host's protected environment settings." >&2; exit 5; }
    case "$project" in ""|*[!A-Za-z0-9_-]*) echo "Invalid Cloudflare Pages project name." >&2; exit 2 ;; esac
    case "$branch" in ""|*[!A-Za-z0-9._/-]*|/*|*..*) echo "Invalid branch name." >&2; exit 2 ;; esac
    echo "Deploying $directory to Cloudflare Pages project $project on branch $branch..."
    CLOUDFLARE_API_TOKEN="$CLOUDFLARE_API_TOKEN" CLOUDFLARE_ACCOUNT_ID="$CLOUDFLARE_ACCOUNT_ID" npx --yes wrangler pages deploy "$directory" --project-name "$project" --branch "$branch" --commit-dirty=true
    ;;
  *) echo "Unsupported deployment provider or mode." >&2; exit 2 ;;
esac
