#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SKILLS="$ROOT/extensions/nexadev.skills/bin/skills.sh"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
sh -n "$SKILLS"
export HOME="$TMP/home"
mkdir -p "$HOME" "$TMP/project"
cd "$TMP/project"
sh "$SKILLS" create project review-pr "Review pull requests with tests and a concise risk summary." > "$TMP/create"
test -f .claude/skills/review-pr/SKILL.md
grep -q '^version: 1.0.0$' .claude/skills/review-pr/SKILL.md
sh "$SKILLS" list > "$TMP/list"
grep -q 'project: .*/review-pr' "$TMP/list"
sh "$SKILLS" validate > "$TMP/validate"
grep -q 'Validated 1 Skill' "$TMP/validate"
if sh "$SKILLS" create project review-pr "duplicate" >/dev/null 2>&1; then
  echo "existing Skill was overwritten" >&2
  exit 1
fi
if sh "$SKILLS" create project '../escape' "bad name" >/dev/null 2>&1; then
  echo "path traversal Skill name was accepted" >&2
  exit 1
fi
if sh "$SKILLS" create project multiline 
  echo "Skill removal accepted missing confirmation" >&2
  exit 1
fi
sh "$SKILLS" create user shared-rules "Shared user-level workflow instructions." >/dev/null
test -f "$HOME/.claude/skills/shared-rules/SKILL.md"
sh "$SKILLS" validate > "$TMP/validate-both"
grep -q 'Validated 2 Skills' "$TMP/validate-both"
sh "$SKILLS" remove project review-pr "REMOVE SKILL" >/dev/null
test ! -e .claude/skills/review-pr
sh "$SKILLS" remove user shared-rules "REMOVE SKILL" >/dev/null
test ! -e "$HOME/.claude/skills/shared-rules"
echo "Skills manager smoke tests passed."
first line\nsecond line' >/dev/null 2>&1; then
  echo "multiline Skill description was accepted" >&2
  exit 1
fi
if sh "$SKILLS" remove project review-pr WRONG >/dev/null 2>&1; then
  echo "Skill removal accepted missing confirmation" >&2
  exit 1
fi
sh "$SKILLS" create user shared-rules "Shared user-level workflow instructions." >/dev/null
test -f "$HOME/.claude/skills/shared-rules/SKILL.md"
sh "$SKILLS" validate > "$TMP/validate-both"
grep -q 'Validated 2 Skills' "$TMP/validate-both"
sh "$SKILLS" remove project review-pr "REMOVE SKILL" >/dev/null
test ! -e .claude/skills/review-pr
sh "$SKILLS" remove user shared-rules "REMOVE SKILL" >/dev/null
test ! -e "$HOME/.claude/skills/shared-rules"
echo "Skills manager smoke tests passed."
