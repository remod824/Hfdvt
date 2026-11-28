#!/bin/sh
set -eu
action=${1:-list}
scope_dir() {
  case "$1" in
    project) root="$PWD/.claude/skills" ;;
    user) root="${HOME:-/tmp}/.claude/skills" ;;
    *) echo "Scope must be project or user" >&2; exit 2 ;;
  esac
  parent=$(dirname "$root")
  [ ! -L "$parent" ] && [ ! -L "$root" ] || { echo "Refusing to use a symlinked Skill storage directory." >&2; exit 2; }
  printf '%s\n' "$root"
}
valid_name() {
  case "$1" in ''|*[!a-z0-9-]*|-*|*-) return 1 ;; esac
  [ "${#1}" -le 48 ]
}
validate_one() {
  file=$1
  dir=$(dirname "$file")
  name=$(basename "$dir")
  [ -f "$file" ] || { echo "Missing SKILL.md: $file" >&2; return 1; }
  python3 - "$file" "$name" <<'PY'
import re, sys
from pathlib import Path
p, folder = Path(sys.argv[1]), sys.argv[2]
text = p.read_text(encoding="utf-8")
if not text.startswith("---\n"):
    raise SystemExit(f"{p}: missing YAML front matter")
parts = text.split("---", 2)
if len(parts) != 3:
    raise SystemExit(f"{p}: malformed YAML front matter")
front = parts[1]
name = re.search(r"(?m)^name:\s*['\"]?([a-z0-9-]+)['\"]?\s*$", front)
desc = re.search(r"(?m)^description:\s*(.+)$", front)
version = re.search(r"(?m)^version:\s*['\"]?([0-9]+\.[0-9]+\.[0-9]+)['\"]?\s*$", front)
if not name or name.group(1) != folder:
    raise SystemExit(f"{p}: name must match folder '{folder}'")
if not desc or not desc.group(1).strip() or len(desc.group(1).strip()) > 1024:
    raise SystemExit(f"{p}: description must be 1..1024 characters")
if not version:
    raise SystemExit(f"{p}: version must use semver (for example 1.0.0)")
if len(text.encode("utf-8")) > 65536:
    raise SystemExit(f"{p}: SKILL.md exceeds 64 KiB")
print(f"OK {folder} v{version.group(1)}")
PY
}
case "$action" in
  list)
    found=0
    for root in "$PWD/.claude/skills" "${HOME:-/tmp}/.claude/skills"; do
      [ -d "$root" ] && [ ! -L "$root" ] && [ ! -L "$(dirname "$root")" ] || continue
      for file in "$root"/*/SKILL.md; do
        [ -f "$file" ] || continue
        found=1
        printf '%s: %s\n' "$([ "$root" = "$PWD/.claude/skills" ] && echo project || echo user)" "$(dirname "$file")"
      done
    done
    [ "$found" = 1 ] || echo "No Skills found. Use Create Skill to add one."
    ;;
  create)
    scope=${2:-}; name=${3:-}; description=${4:-}
    valid_name "$name" || { echo "Invalid Skill name; use lowercase letters, digits and hyphens (max 48)." >&2; exit 2; }
    [ -n "$description" ] && [ "${#description}" -le 1024 ] || { echo "Description must be 1..1024 characters." >&2; exit 2; }
    case "$description" in *\"*|*\\*) echo "Description cannot contain quotes or backslashes." >&2; exit 2 ;; esac
    if [ "$(printf "%s" "$description" | wc -l)" -gt 0 ] || printf "%s" "$description" | LC_ALL=C grep "[[:cntrl:]]" >/dev/null 2>&1; then echo "Description must be a single line without control characters." >&2; exit 2; fi
    root=$(scope_dir "$scope")
    target="$root/$name"
    [ ! -e "$target" ] || { echo "Skill already exists; refusing to overwrite it." >&2; exit 3; }
    mkdir -p "$target"
    cat > "$target/SKILL.md" <<EOF
---
name: $name
description: "$description"
version: 1.0.0
---

# $name

Describe the workflow, constraints and expected output here.

## Instructions

- Keep instructions specific and testable.
- Never put API keys, passwords or other secrets in this file.
- Review all instructions before enabling an agent that can read this Skill.
EOF
    validate_one "$target/SKILL.md"
    echo "Created $scope Skill: $target/SKILL.md"
    ;;
  validate)
    errors=0
    count=0
    for root in "$PWD/.claude/skills" "${HOME:-/tmp}/.claude/skills"; do
      [ -d "$root" ] || continue
      for file in "$root"/*/SKILL.md; do
        [ -f "$file" ] || continue
        count=$((count + 1))
        validate_one "$file" || errors=$((errors + 1))
      done
    done
    [ "$count" -gt 0 ] || { echo "No Skills found."; exit 0; }
    [ "$errors" -eq 0 ] || { echo "$errors Skill(s) failed validation." >&2; exit 1; }
    echo "Validated $count Skill(s)."
    ;;
  export|import|snapshot|history|rollback)
    exec python3 "$(dirname "$0")/skill_archive.py" "$@"
    ;;
  remove)
    scope=${2:-}; name=${3:-}; confirm=${4:-}
    valid_name "$name" || { echo "Invalid Skill name." >&2; exit 2; }
    [ "$confirm" = "REMOVE SKILL" ] || { echo "Confirmation phrase did not match; nothing removed." >&2; exit 2; }
    root=$(scope_dir "$scope")
    target="$root/$name"
    case "$target" in "$root"/*) ;; *) echo "Invalid target." >&2; exit 2 ;; esac
    [ ! -L "$target" ] || { echo "Refusing to remove a symlinked Skill." >&2; exit 2; }
    [ -f "$target/SKILL.md" ] || { echo "Skill not found." >&2; exit 1; }
    rm -rf "$target"
    echo "Removed $scope Skill: $name"
    ;;
  *) echo "Usage: skills.sh list | create project|user NAME DESCRIPTION | validate | remove project|user NAME 'REMOVE SKILL' | export SCOPE NAME ZIP | import SCOPE ZIP | snapshot SCOPE NAME | history SCOPE NAME | rollback SCOPE NAME VERSION 'RESTORE SKILL VERSION'" >&2; exit 2 ;;
esac
