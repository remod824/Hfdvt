#!/usr/bin/env bash
set -euxo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SKILLS="$ROOT/extensions/nexadev.skills/bin/skills.sh"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
sh -n "$SKILLS"
python3 -m py_compile "$ROOT/extensions/nexadev.skills/bin/skill_archive.py"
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
multiline=$'first line\nsecond line'
if sh "$SKILLS" create project multiline "$multiline" >/dev/null 2>&1; then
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
grep -q 'Validated 2 Skill' "$TMP/validate-both"

# Safe archive import/export and explicit snapshot/rollback.
sh "$SKILLS" snapshot project review-pr > "$TMP/snapshot"
version=$(sed -n 's/^Snapshot created: \([^ ]*\).*/\1/p' "$TMP/snapshot")
test -n "$version"
sh "$SKILLS" history project review-pr | grep -q "$version"

# Snapshot creation must not follow or overwrite a pre-existing symlink.
python3 - "$ROOT/extensions/nexadev.skills/bin/skill_archive.py" <<'PY'
import hashlib, importlib.util, pathlib, sys
from datetime import datetime
module_path = pathlib.Path(sys.argv[1])
spec = importlib.util.spec_from_file_location("skill_archive", module_path)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
class FixedDateTime(datetime):
    @classmethod
    def now(cls, tz=None):
        return cls(2026, 1, 1, 1, 2, 3, tzinfo=tz)
module.datetime = FixedDateTime
module.secrets.token_hex = lambda size: "deadbeef"
folder = pathlib.Path(".claude/skills/review-pr")
data = (folder / "SKILL.md").read_bytes()
version = "20260101T010203Z-" + hashlib.sha256(data).hexdigest()[:12] + "-deadbeef"
outside = pathlib.Path(sys.argv[1]).parent / "snapshot-outside"
outside.write_text("must remain untouched", encoding="utf-8")
target = folder / ".versions" / (version + ".md")
target.symlink_to(outside)
try:
    module.snapshot("project", "review-pr")
except SystemExit:
    pass
else:
    raise SystemExit("snapshot creation accepted a symlink destination")
assert outside.read_text(encoding="utf-8") == "must remain untouched"
assert target.is_symlink()
target.unlink()
PY
# A pre-created predictable temp-name symlink must not redirect ZIP output.
printf 'export target remains unchanged' > "$TMP/export-outside"
ln -s "$TMP/export-outside" "$TMP/review-pr.zip.tmp"
sh "$SKILLS" export project review-pr "$TMP/review-pr.zip" > "$TMP/export"
[ "$(cat "$TMP/export-outside")" = "export target remains unchanged" ]
test -L "$TMP/review-pr.zip.tmp"
rm "$TMP/review-pr.zip.tmp"
test -s "$TMP/review-pr.zip"
sh "$SKILLS" remove project review-pr "REMOVE SKILL" >/dev/null
sh "$SKILLS" import project "$TMP/review-pr.zip" > "$TMP/import"
grep -q 'Imported review-pr' "$TMP/import"
test -f .claude/skills/review-pr/SKILL.md
sh "$SKILLS" snapshot project review-pr > "$TMP/snapshot2"
version2=$(sed -n 's/^Snapshot created: \([^ ]*\).*/\1/p' "$TMP/snapshot2")
printf '\n## Changed\n\nTemporary content.\n' >> .claude/skills/review-pr/SKILL.md
if sh "$SKILLS" rollback project review-pr "$version2" WRONG >/dev/null 2>&1; then
  echo "Skill rollback accepted missing confirmation" >&2
  exit 1
fi
sh "$SKILLS" rollback project review-pr "$version2" "RESTORE SKILL VERSION" > "$TMP/rollback"
! grep -q 'Temporary content' .claude/skills/review-pr/SKILL.md

# A malformed/corrupted snapshot must not damage the active Skill.
cp .claude/skills/review-pr/SKILL.md "$TMP/working-skill.md"
bad_version="20260101T010101Z-aaaaaaaaaaaa"
printf '%s\n' 'not valid front matter' > ".claude/skills/review-pr/.versions/$bad_version.md"
if sh "$SKILLS" rollback project review-pr "$bad_version" "RESTORE SKILL VERSION" >/dev/null 2>&1; then
  echo "corrupt Skill snapshot was restored" >&2
  exit 1
fi
cmp "$TMP/working-skill.md" .claude/skills/review-pr/SKILL.md
python3 - "$TMP/evil.zip" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1], "w") as z:
    z.writestr("../escaped/SKILL.md", "---\nname: escaped\ndescription: bad\nversion: 1.0.0\n---\n")
PY
if sh "$SKILLS" import project "$TMP/evil.zip" >/dev/null 2>&1; then
  echo "Skill archive traversal was accepted" >&2
  exit 1
fi
test ! -e "$TMP/escaped"

# Archive input/output symlinks must never redirect import or export.
printf 'untouched archive target' > "$TMP/archive-target"
ln -s "$TMP/archive-target" "$TMP/archive-link.zip"
if sh "$SKILLS" export project review-pr "$TMP/archive-link.zip" >/dev/null 2>&1; then
  echo "Skill export followed a symlinked archive destination" >&2
  exit 1
fi
[ "$(cat "$TMP/archive-target")" = "untouched archive target" ]
ln -s "$TMP/review-pr.zip" "$TMP/import-link.zip"
if sh "$SKILLS" import project "$TMP/import-link.zip" >/dev/null 2>&1; then
  echo "Skill import followed a symlinked archive source" >&2
  exit 1
fi

sh "$SKILLS" remove project review-pr "REMOVE SKILL" >/dev/null
sh "$SKILLS" remove user shared-rules "REMOVE SKILL" >/dev/null
rm -rf .claude
mkdir -p "$TMP/skill-outside"
ln -s "$TMP/skill-outside" .claude
if sh "$SKILLS" create project escaped "Must not write outside the project." >/dev/null 2>&1; then
  echo "Skill manager followed a symlinked .claude directory" >&2
  exit 1
fi
if python3 "$ROOT/extensions/nexadev.skills/bin/skill_archive.py" snapshot project review-pr >/dev/null 2>&1; then
  echo "Skill archive manager followed a symlinked .claude directory" >&2
  exit 1
fi
test ! -e "$TMP/skill-outside/skills/escaped"
echo "Skills manager smoke tests passed."
