#!/usr/bin/env python3
"""Backup-first Git conflict inspection and recovery; never creates commits or pushes."""
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path

MAX_DIFF = 48 * 1024
VERSIONS = {"base": 1, "ours": 2, "theirs": 3}

def fail(message, code=2):
    print(message, file=sys.stderr)
    raise SystemExit(code)

def git(root, *args, check=True):
    result = subprocess.run(["git", *args], cwd=root, stdout=subprocess.PIPE,
                            stderr=subprocess.PIPE, check=False)
    if check and result.returncode:
        fail(result.stderr.decode("utf-8", "replace")[:2000] or "Git command failed")
    return result

def context():
    root = Path(git(Path.cwd(), "rev-parse", "--show-toplevel").stdout.decode().strip()).resolve()
    git_dir = Path(git(root, "rev-parse", "--absolute-git-dir").stdout.decode().strip()).resolve()
    return root, git_dir

def safe_path(root, raw):
    if not raw or any(ord(char) < 32 or ord(char) == 127 for char in raw):
        fail("Invalid project-relative path")
    candidate = Path(raw)
    if candidate.is_absolute() or any(part in ("", ".", "..") for part in candidate.parts):
        fail("Path must be project-relative and cannot contain traversal segments")
    target = root.joinpath(candidate)
    parent = target.parent.resolve()
    try:
        parent.relative_to(root)
    except ValueError:
        fail("Path resolves outside the Git workspace")
    if target.is_symlink():
        fail("Symlink conflict targets are not supported")
    return candidate.as_posix(), target

def atomic_private_write(directory, name, data):
    """Replace a private backup file without following a planted path."""
    fd, temp_name = tempfile.mkstemp(prefix=f".{name}.", dir=str(directory))
    try:
        with os.fdopen(fd, "wb") as stream:
            stream.write(data)
            stream.flush()
            os.fsync(stream.fileno())
        os.chmod(temp_name, 0o600)
        os.replace(temp_name, directory / name)
    finally:
        try:
            os.unlink(temp_name)
        except FileNotFoundError:
            pass


def conflict_stages(root, path):
    raw = git(root, "ls-files", "-u", "-z", "--", path).stdout
    stages = {}
    for record in raw.split(b"\0"):
        if not record:
            continue
        metadata, item_path = record.split(b"\t", 1)
        mode, oid, stage = metadata.decode("ascii").split()
        if item_path.decode("utf-8", "surrogateescape") != path:
            continue
        if mode not in ("100644", "100755"):
            fail("Only regular text files can be backed up by this recovery helper")
        stages[int(stage)] = (mode, oid)
    return stages

def backup(root, git_dir, path):
    stages = conflict_stages(root, path)
    if not stages:
        fail("This path has no unresolved Git index stages")
    key = hashlib.sha256(path.encode("utf-8")).hexdigest()
    backup_root = git_dir / "nexadev-conflict-backups"
    if backup_root.is_symlink():
        fail("Conflict backup root cannot be a symbolic link")
    backup_root.mkdir(parents=True, exist_ok=True, mode=0o700)
    os.chmod(backup_root, 0o700)
    directory = backup_root / key
    if directory.is_symlink():
        fail("Conflict backup directory cannot be a symbolic link")
    os.chmod(directory.parent, 0o700)
    directory.mkdir(parents=True, exist_ok=True, mode=0o700)
    os.chmod(directory, 0o700)
    manifest = {"version": 1, "path": path, "stages": {}}
    for stage, label in ((1, "base"), (2, "ours"), (3, "theirs")):
        if stage not in stages:
            continue
        mode, oid = stages[stage]
        data = git(root, "cat-file", "blob", oid).stdout
        if len(data) > 16 * 1024 * 1024:
            fail("Conflict stage exceeds the 16 MiB backup limit")
        if bytes([0]) in data:
            fail("Binary conflict stages are not supported")
        atomic_private_write(directory, f"{label}.bin", data)
        manifest["stages"][label] = {"mode": mode, "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}
    manifest_data = (json.dumps(manifest, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
    atomic_private_write(directory, "manifest.json", manifest_data)
    print(f"Backed up {len(stages)} conflict stage(s) for {path} inside .git/nexadev-conflict-backups.")

def read_backup_manifest(git_dir, path):
    key = hashlib.sha256(path.encode("utf-8")).hexdigest()
    backup_root = git_dir / "nexadev-conflict-backups"
    directory = backup_root / key
    manifest_file = directory / "manifest.json"
    if backup_root.is_symlink() or directory.is_symlink() or manifest_file.is_symlink():
        fail("Conflict backup path contains an unexpected symlink")
    try:
        if not manifest_file.is_file() or manifest_file.stat().st_size > 16 * 1024:
            fail("Conflict backup manifest is missing or exceeds the size limit")
        manifest = json.loads(manifest_file.read_text(encoding="utf-8"))
        if (not isinstance(manifest, dict) or manifest.get("version") != 1 or
                manifest.get("path") != path or not isinstance(manifest.get("stages"), dict) or
                not manifest["stages"]):
            fail("Conflict backup manifest is invalid")
        return directory, manifest
    except (OSError, ValueError, TypeError) as exc:
        fail(f"Conflict backup is unavailable: {exc}")


def load_backup(git_dir, path, version):
    if version not in VERSIONS:
        fail("Version must be base, ours or theirs")
    directory, manifest = read_backup_manifest(git_dir, path)
    if version not in manifest["stages"]:
        fail("Requested conflict backup version is unavailable")
    data_file = directory / f"{version}.bin"
    if data_file.is_symlink():
        fail("Conflict backup contains an unexpected symlink")
    try:
        meta = manifest["stages"][version]
        if not isinstance(meta, dict) or meta.get("mode") not in ("100644", "100755"):
            fail("Conflict backup has an unsupported file mode")
        data = data_file.read_bytes()
        if (not isinstance(meta.get("bytes"), int) or len(data) != meta["bytes"] or
                len(data) > 16 * 1024 * 1024 or
                not isinstance(meta.get("sha256"), str) or
                not re.fullmatch(r"[a-f0-9]{64}", meta["sha256"]) or
                hashlib.sha256(data).hexdigest() != meta["sha256"]):
            fail("Conflict backup failed its integrity check")
        return data, meta["mode"]
    except OSError as exc:
        fail(f"Conflict backup is unavailable: {exc}")

def restore(root, git_dir, path, version):
    data, mode = load_backup(git_dir, path, version)
    target = root / path
    if not target.parent.is_dir():
        fail("Target parent directory does not exist")
    fd, temp_name = tempfile.mkstemp(prefix=".nexadev-restore-", dir=str(target.parent))
    try:
        with os.fdopen(fd, "wb") as stream:
            stream.write(data)
        os.chmod(temp_name, 0o755 if mode == "100755" else 0o644)
        os.replace(temp_name, target)
    finally:
        try:
            os.unlink(temp_name)
        except FileNotFoundError:
            pass
    print(f"Restored {version} version of {path}. The index remains unresolved until you review and stage it.")

def check(root, path):
    target = root / path
    if not target.is_file() or target.is_symlink():
        fail("Resolved file is missing or is not a regular file")
    data = target.read_bytes()
    if bytes([0]) in data:
        fail("Binary files cannot be checked as text conflict resolutions")
    if re.search(rb"(?m)^(<<<<<<<|=======|>>>>>>>)", data):
        fail("Conflict markers remain in the working file")
    diff = git(root, "diff", "--check", "HEAD", "--", path, check=False)
    if diff.returncode or diff.stdout or diff.stderr:
        fail("Git whitespace check failed: " + (diff.stdout + diff.stderr).decode("utf-8", "replace")[:1200])
    if not conflict_stages(root, path):
        fail("No unresolved index stages remain for this path")
    print(f"{path}: no conflict markers; whitespace check passed; ready for explicit staging.")

def main():
    if len(sys.argv) < 2:
        fail("Usage: git_recovery.py list|backup PATH|inspect PATH|check PATH|restore PATH VERSION CONFIRM|stage PATH CONFIRM")
    action = sys.argv[1]
    root, git_dir = context()
    if action == "list":
        paths = [p.decode("utf-8", "replace") for p in git(root, "diff", "--name-only", "--diff-filter=U", "-z").stdout.split(b"\0") if p]
        print("\n".join(paths) if paths else "No unresolved merge conflicts.")
        return
    if len(sys.argv) < 3:
        fail(f"{action} requires a path")
    path, target = safe_path(root, sys.argv[2])
    if action == "backup":
        backup(root, git_dir, path)
    elif action == "inspect":
        if not conflict_stages(root, path):
            fail("Path is not currently conflicted")
        diff = git(root, "diff", "--cc", "--", path).stdout
        if len(diff) > MAX_DIFF:
            fail("Combined conflict diff exceeds 48 KiB; inspect a smaller file")
        print(diff.decode("utf-8", "replace") or "No combined diff is available.")
    elif action == "check":
        check(root, path)
    elif action == "restore":
        if len(sys.argv) != 5 or sys.argv[4] != "RESTORE CONFLICT VERSION":
            fail("Type RESTORE CONFLICT VERSION to restore a saved stage")
        restore(root, git_dir, path, sys.argv[3])
    elif action == "stage":
        if len(sys.argv) != 4 or sys.argv[3] != "STAGE RESOLVED FILE":
            fail("Type STAGE RESOLVED FILE to stage the resolved file")
        key = hashlib.sha256(path.encode("utf-8")).hexdigest()
        try:
            _, manifest = read_backup_manifest(git_dir, path)
            first_version = next(iter(manifest["stages"]))
            load_backup(git_dir, path, first_version)
        except OSError as exc:
            fail(f"Create a conflict backup before staging the resolution: {exc}")
        check(root, path)
        git(root, "add", "--", path)
        if conflict_stages(root, path):
            fail("Git still reports unresolved index stages after staging")
        print(f"Staged resolved file: {path}. No commit was created.")
    else:
        fail("Unknown Git recovery action")

if __name__ == "__main__":
    main()
