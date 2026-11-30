#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PY="$ROOT/extensions/nexadev.git-recovery/bin/git_recovery.py"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
python3 -m py_compile "$PY"
REPO="$TMP/repo"
mkdir -p "$REPO"
cd "$REPO"
git init -q
git config user.name "NexaDev Test"
git config user.email "nexadev-test@example.invalid"
git branch -M main
printf 'base\n' > conflict.txt
git add conflict.txt
git commit -qm base
git branch feature
printf 'ours\n' > conflict.txt
git commit -qam ours
git checkout -q feature
printf 'theirs\n' > conflict.txt
git commit -qam theirs
git checkout -q main
if git merge feature >/dev/null 2>&1; then
  echo "test setup did not create a merge conflict" >&2
  exit 1
fi
python3 "$PY" list | grep -q '^conflict.txt
python3 "$PY" inspect conflict.txt | grep -q 'ours'
python3 "$PY" restore conflict.txt ours "RESTORE CONFLICT VERSION" | grep -q 'Restored ours'
grep -q '^ours$' conflict.txt
python3 "$PY" check conflict.txt | grep -q 'ready for explicit staging'
if python3 "$PY" stage conflict.txt WRONG >/dev/null 2>&1; then
  echo "Git recovery staged without explicit confirmation" >&2
  exit 1
fi
printf 'resolved\n' > conflict.txt
python3 "$PY" check conflict.txt | grep -q 'ready for explicit staging'
python3 "$PY" stage conflict.txt "STAGE RESOLVED FILE" | grep -q 'No commit was created'
[ -z "$(git ls-files -u)" ]
git status --porcelain | grep -q '^M  conflict.txt\|^MM conflict.txt\|^ M conflict.txt'
if python3 "$PY" restore ../outside ours "RESTORE CONFLICT VERSION" >/dev/null 2>&1; then
  echo "Git recovery accepted a traversal path" >&2
  exit 1
fi
echo "Git conflict backup, restore, check and explicit staging tests passed."


# Existing symlinks at backup filenames must be replaced, never followed.
key=$(python3 -c 'import hashlib; print(hashlib.sha256(b"conflict.txt").hexdigest())')
git_dir=$(git rev-parse --absolute-git-dir)
backup_dir="$git_dir/nexadev-conflict-backups/$key"
mkdir -p "$backup_dir"
printf 'outside backup target' > "$TMP/outside-backup"
ln -s "$TMP/outside-backup" "$backup_dir/base.bin"
ln -s "$TMP/outside-backup" "$backup_dir/manifest.tmp"
python3 "$PY" backup conflict.txt | grep -q 'Backed up 3 conflict stage'
[ "$(cat "$TMP/outside-backup")" = "outside backup target" ]
test ! -L "$backup_dir/base.bin"
test -L "$backup_dir/manifest.tmp"
test -f "$backup_dir/manifest.json"
python3 "$PY" backup conflict.txt | grep -q 'Backed up 3 conflict stage'
python3 "$PY" inspect conflict.txt | grep -q 'ours'
python3 "$PY" restore conflict.txt ours "RESTORE CONFLICT VERSION" | grep -q 'Restored ours'
grep -q '^ours$' conflict.txt
python3 "$PY" check conflict.txt | grep -q 'ready for explicit staging'
if python3 "$PY" stage conflict.txt WRONG >/dev/null 2>&1; then
  echo "Git recovery staged without explicit confirmation" >&2
  exit 1
fi
printf 'resolved\n' > conflict.txt
python3 "$PY" check conflict.txt | grep -q 'ready for explicit staging'
python3 "$PY" stage conflict.txt "STAGE RESOLVED FILE" | grep -q 'No commit was created'
[ -z "$(git ls-files -u)" ]
git status --porcelain | grep -q '^M  conflict.txt\|^MM conflict.txt\|^ M conflict.txt'
if python3 "$PY" restore ../outside ours "RESTORE CONFLICT VERSION" >/dev/null 2>&1; then
  echo "Git recovery accepted a traversal path" >&2
  exit 1
fi
echo "Git conflict backup, restore, check and explicit staging tests passed."
