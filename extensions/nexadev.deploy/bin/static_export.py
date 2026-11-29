#!/usr/bin/env python3
"""Create a bounded, secret-filtered ZIP of a static build directory."""
import os
import sys
import tempfile
import zipfile
from pathlib import Path

MAX_FILES = 10000
MAX_ENTRIES = 20000
MAX_FILE_BYTES = 25 * 1024 * 1024
MAX_TOTAL_BYTES = 100 * 1024 * 1024
SKIP_DIRS = {".git", ".svn", ".hg", "node_modules", ".nexadev", ".idea"}
SKIP_NAMES = {".npmrc", ".pypirc", ".netrc", ".git-credentials", "credentials",
              "credentials.json", "secrets.json", "id_rsa", "id_ed25519",
              "local.properties", "gradle.properties", "known_hosts"}
SECRET_SUFFIXES = {".pem", ".p12", ".pfx", ".jks", ".keystore", ".key"}
SECRET_WORDS = ("secret", "credential", "token", "private-key")


def fail(message):
    raise SystemExit(message)


def inside(root, path):
    try:
        path.relative_to(root)
        return True
    except ValueError:
        return False


def safe_relative(value, label):
    path = Path(value)
    if not value or path.is_absolute() or any(part in ("", ".", "..") for part in path.parts):
        fail(f"{label} must be a non-empty workspace-relative path without traversal.")
    return path


def main(args):
    if len(args) != 2:
        fail("Usage: static_export.py SOURCE_DIRECTORY DESTINATION_ZIP")
    root = Path.cwd().resolve()
    source_rel = safe_relative(args[0], "Source directory")
    destination_rel = safe_relative(args[1], "Destination")
    source = root / source_rel
    target = root / destination_rel
    cursor = root
    for part in source_rel.parts:
        cursor = cursor / part
        if cursor.is_symlink():
            fail("Source path contains a symbolic link.")
    if not source.is_dir():
        fail("Static build output directory does not exist.")
    source = source.resolve()
    if not inside(root, source):
        fail("Source directory resolves outside the workspace.")
    cursor = root
    for part in destination_rel.parts[:-1]:
        cursor = cursor / part
        if cursor.is_symlink():
            fail("Destination path contains a symbolic link.")
    parent = target.parent
    if not parent.is_dir() or parent.is_symlink():
        fail("Destination parent must be an existing, non-symlink workspace directory.")
    resolved_parent = parent.resolve()
    if not inside(root, resolved_parent):
        fail("Destination resolves outside the workspace.")
    target = resolved_parent / target.name
    if target.exists() or target.is_symlink():
        fail("Destination already exists; refusing to overwrite it.")
    if inside(source, target):
        fail("ZIP destination cannot be inside the source directory.")

    files = []
    total = 0
    visited = 0
    for current, dirs, names in os.walk(source, topdown=True, followlinks=False):
        base = Path(current)
        visited += len(dirs) + len(names)
        if visited > MAX_ENTRIES:
            fail("Static build output contains more than 20,000 filesystem entries.")
        kept = []
        for name in dirs:
            entry = base / name
            if entry.is_symlink():
                fail("Build output contains a symbolic-link directory.")
            if name not in SKIP_DIRS:
                kept.append(name)
        dirs[:] = kept
        for name in names:
            entry = base / name
            if entry.is_symlink():
                fail("Build output contains a symbolic-link file.")
            if not entry.is_file():
                continue
            lower = name.lower()
            if lower.startswith(".env") or lower in SKIP_NAMES or any(word in lower for word in SECRET_WORDS):
                continue
            if entry.suffix.lower() in SECRET_SUFFIXES:
                continue
            size = entry.stat().st_size
            if size > MAX_FILE_BYTES:
                fail(f"Build artifact file exceeds 25 MiB: {entry.relative_to(source)}")
            total += size
            if total > MAX_TOTAL_BYTES:
                fail("Static build output exceeds 100 MiB uncompressed.")
            files.append(entry)
            if len(files) > MAX_FILES:
                fail("Static build output contains more than 10,000 files.")
    if not files:
        fail("No eligible static build files were found.")
    fd, temp_name = tempfile.mkstemp(prefix=".nexadev-artifact-", suffix=".tmp", dir=str(resolved_parent))
    os.close(fd)
    try:
        with zipfile.ZipFile(temp_name, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as archive:
            for file in sorted(files, key=lambda p: p.relative_to(source).as_posix()):
                archive.write(file, file.relative_to(source).as_posix())
        os.chmod(temp_name, 0o600)
        if target.exists() or target.is_symlink():
            fail("Destination appeared while the archive was being created.")
        # Exclusive hard-link installation is atomic and never replaces a raced-in target.
        os.link(temp_name, target)
        os.unlink(temp_name)
    finally:
        if os.path.exists(temp_name):
            os.unlink(temp_name)
    print(f"Exported {len(files)} static build file(s), {total} bytes, to {target.relative_to(root)}.")


if __name__ == "__main__":
    main(sys.argv[1:])
