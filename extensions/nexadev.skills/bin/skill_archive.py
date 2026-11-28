#!/usr/bin/env python3
"""Safe ZIP import/export and explicit snapshot/rollback for NexaDev Skills."""
import hashlib
import os
import re
import shutil
import sys
import tempfile
import zipfile
from datetime import datetime, timezone
from pathlib import Path, PurePosixPath

MAX_FILES = 100
MAX_TOTAL = 2 * 1024 * 1024
NAME_RE = re.compile(r"^[a-z0-9][a-z0-9-]{0,47}$")
VERSION_RE = re.compile(r"^[0-9]+\.[0-9]+\.[0-9]+$")


def fail(message):
    raise SystemExit(message)


def root_for(scope):
    if scope == "project":
        return Path.cwd() / ".claude" / "skills"
    if scope == "user":
        return Path.home() / ".claude" / "skills"
    fail("Scope must be project or user")


def skill_dir(scope, name):
    if not NAME_RE.fullmatch(name):
        fail("Invalid Skill name.")
    root = root_for(scope)
    root.mkdir(parents=True, exist_ok=True)
    target = root / name
    if target.is_symlink():
        fail("Refusing to follow a Skill symlink.")
    return target


def validate_skill(folder, expected_name):
    file = folder / "SKILL.md"
    if not file.is_file() or file.is_symlink():
        fail("Skill archive must contain a regular SKILL.md file.")
    raw = file.read_bytes()
    if len(raw) > 65536:
        fail("SKILL.md exceeds 64 KiB.")
    text = raw.decode("utf-8")
    if not text.startswith("---\n"):
        fail("SKILL.md is missing YAML front matter.")
    parts = text.split("---", 2)
    if len(parts) != 3:
        fail("Malformed YAML front matter.")
    front = parts[1]
    name = re.search(r"(?m)^name:\s*['\"]?([a-z0-9-]+)['\"]?\s*$", front)
    desc = re.search(r"(?m)^description:\s*(.+)$", front)
    version = re.search(r"(?m)^version:\s*['\"]?([0-9]+\.[0-9]+\.[0-9]+)['\"]?\s*$", front)
    if not name or name.group(1) != expected_name:
        fail("Skill name must match its folder name.")
    if not desc or not desc.group(1).strip() or len(desc.group(1).strip()) > 1024:
        fail("Skill description must contain 1..1024 characters.")
    if not version or not VERSION_RE.fullmatch(version.group(1)):
        fail("Skill version must use semver.")
    return version.group(1)


def export_skill(scope, name, archive):
    folder = skill_dir(scope, name)
    version = validate_skill(folder, name)
    out = Path(archive).expanduser().resolve()
    if folder.resolve() == out or folder.resolve() in out.parents:
        fail("Archive output cannot be inside the Skill folder.")
    out.parent.mkdir(parents=True, exist_ok=True)
    tmp = out.with_name(out.name + ".tmp")
    try:
        with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as z:
            for file in sorted(folder.rglob("*")):
                if file.is_symlink():
                    fail("Skill contains a symlink; export refused.")
                if file.is_file():
                    rel = file.relative_to(folder).as_posix()
                    if rel.startswith("/") or ".." in PurePosixPath(rel).parts:
                        fail("Unsafe Skill path.")
                    z.write(file, f"{name}/{rel}")
        os.replace(tmp, out)
    finally:
        if tmp.exists():
            tmp.unlink()
    print(f"Exported {name} v{version} to {out}")


def import_skill(scope, archive):
    src = Path(archive).expanduser().resolve()
    if not src.is_file():
        fail("Archive file not found.")
    with zipfile.ZipFile(src) as z:
        infos = z.infolist()
        if not infos or len(infos) > MAX_FILES:
            fail("Archive must contain 1..100 entries.")
        total = 0
        names = []
        for info in infos:
            path = PurePosixPath(info.filename)
            if path.is_absolute() or not path.parts or any(x in ("", ".", "..") for x in path.parts):
                fail("Unsafe path in Skill archive.")
            mode = (info.external_attr >> 16) & 0xFFFF
            if mode and (mode & 0o170000) == 0o120000:
                fail("Symlinks are not allowed in Skill archives.")
            total += info.file_size
            if info.file_size > MAX_TOTAL or total > MAX_TOTAL:
                fail("Skill archive exceeds 2 MiB uncompressed.")
            names.append(path.parts[0])
        if len(set(names)) != 1 or not NAME_RE.fullmatch(names[0]):
            fail("Archive must contain exactly one valid Skill folder.")
        name = names[0]
        target = skill_dir(scope, name)
        if target.exists():
            fail("Skill already exists; import never overwrites existing Skills.")
        with tempfile.TemporaryDirectory(prefix="nexadev-skill-") as tmp:
            staging = Path(tmp) / name
            staging.mkdir()
            for info in infos:
                path = PurePosixPath(info.filename)
                if len(path.parts) < 2:
                    continue
                dest = staging.joinpath(*path.parts[1:])
                dest.parent.mkdir(parents=True, exist_ok=True)
                if info.is_dir():
                    dest.mkdir(parents=True, exist_ok=True)
                else:
                    with z.open(info) as inp, dest.open("xb") as out:
                        shutil.copyfileobj(inp, out)
            version = validate_skill(staging, name)
            target.parent.mkdir(parents=True, exist_ok=True)
            os.replace(staging, target)
        print(f"Imported {name} v{version} into {scope} scope")


def snapshot(scope, name):
    folder = skill_dir(scope, name)
    version = validate_skill(folder, name)
    source = folder / "SKILL.md"
    data = source.read_bytes()
    digest = hashlib.sha256(data).hexdigest()[:12]
    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    version_id = f"{stamp}-{digest}"
    history = folder / ".versions"
    if history.is_symlink():
        fail("Refusing to follow version history symlink.")
    history.mkdir(exist_ok=True)
    dest = history / f"{version_id}.md"
    if not dest.exists():
        dest.write_bytes(data)
        os.chmod(dest, 0o600)
    print(f"Snapshot created: {version_id} (Skill v{version})")


def history(scope, name):
    folder = skill_dir(scope, name)
    validate_skill(folder, name)
    history_dir = folder / ".versions"
    if history_dir.is_symlink():
        fail("Refusing to follow version history symlink.")
    if not history_dir.is_dir():
        print("No snapshots yet.")
        return
    found = False
    for file in sorted(history_dir.glob("*.md")):
        if file.is_symlink() or not file.is_file():
            continue
        found = True
        print(file.stem)
    if not found:
        print("No snapshots yet.")


def rollback(scope, name, version_id, confirmation):
    if confirmation != "RESTORE SKILL VERSION":
        fail("Exact confirmation phrase required; Skill was not changed.")
    if not re.fullmatch(r"[0-9]{8}T[0-9]{6}Z-[a-f0-9]{12}", version_id):
        fail("Invalid version identifier.")
    folder = skill_dir(scope, name)
    validate_skill(folder, name)
    history_dir = folder / ".versions"
    if history_dir.is_symlink():
        fail("Refusing to follow version history symlink.")
    source = history_dir / f"{version_id}.md"
    if source.is_symlink() or not source.is_file():
        fail("Snapshot not found.")
    # Keep the current version recoverable before restoring an older snapshot.
    snapshot(scope, name)
    data = source.read_bytes()
    tmp = folder / "SKILL.md.tmp"
    tmp.write_bytes(data)
    os.replace(tmp, folder / "SKILL.md")
    validate_skill(folder, name)
    print(f"Restored {name} from {version_id}")


def main(args):
    if not args:
        fail("Expected export, import, snapshot, history or rollback.")
    action, *rest = args
    if action == "export" and len(rest) == 3:
        export_skill(*rest)
    elif action == "import" and len(rest) == 2:
        import_skill(*rest)
    elif action == "snapshot" and len(rest) == 2:
        snapshot(*rest)
    elif action == "history" and len(rest) == 2:
        history(*rest)
    elif action == "rollback" and len(rest) == 4:
        rollback(*rest)
    else:
        fail("Usage: skill_archive.py export SCOPE NAME ZIP | import SCOPE ZIP | snapshot SCOPE NAME | history SCOPE NAME | rollback SCOPE NAME VERSION 'RESTORE SKILL VERSION'")


if __name__ == "__main__":
    main(sys.argv[1:])
, front)
    desc = re.search(r"(?m)^description:\s*(.+)$", front)
    version = re.search(r"(?m)^version:\s*['\"]?([0-9]+\.[0-9]+\.[0-9]+)['\"]?\s*$", front)
    if not name or name.group(1) != expected_name:
        fail("Skill name must match its folder name.")
    if not desc or not desc.group(1).strip() or len(desc.group(1).strip()) > 1024:
        fail("Skill description must contain 1..1024 characters.")
    if not version or not VERSION_RE.fullmatch(version.group(1)):
        fail("Skill version must use semver.")
    return version.group(1)


def export_skill(scope, name, archive):
    folder = skill_dir(scope, name)
    version = validate_skill(folder, name)
    out = Path(archive).expanduser().resolve()
    if folder.resolve() == out or folder.resolve() in out.parents:
        fail("Archive output cannot be inside the Skill folder.")
    out.parent.mkdir(parents=True, exist_ok=True)
    tmp = out.with_name(out.name + ".tmp")
    try:
        with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as z:
            for file in sorted(folder.rglob("*")):
                if file.is_symlink():
                    fail("Skill contains a symlink; export refused.")
                if file.is_file():
                    rel = file.relative_to(folder).as_posix()
                    if rel.startswith("/") or ".." in PurePosixPath(rel).parts:
                        fail("Unsafe Skill path.")
                    z.write(file, f"{name}/{rel}")
        os.replace(tmp, out)
    finally:
        if tmp.exists():
            tmp.unlink()
    print(f"Exported {name} v{version} to {out}")


def import_skill(scope, archive):
    src = Path(archive).expanduser().resolve()
    if not src.is_file():
        fail("Archive file not found.")
    with zipfile.ZipFile(src) as z:
        infos = z.infolist()
        if not infos or len(infos) > MAX_FILES:
            fail("Archive must contain 1..100 entries.")
        total = 0
        names = []
        for info in infos:
            path = PurePosixPath(info.filename)
            if path.is_absolute() or not path.parts or any(x in ("", ".", "..") for x in path.parts):
                fail("Unsafe path in Skill archive.")
            mode = (info.external_attr >> 16) & 0xFFFF
            if mode and (mode & 0o170000) == 0o120000:
                fail("Symlinks are not allowed in Skill archives.")
            total += info.file_size
            if info.file_size > MAX_TOTAL or total > MAX_TOTAL:
                fail("Skill archive exceeds 2 MiB uncompressed.")
            names.append(path.parts[0])
        if len(set(names)) != 1 or not NAME_RE.fullmatch(names[0]):
            fail("Archive must contain exactly one valid Skill folder.")
        name = names[0]
        target = skill_dir(scope, name)
        if target.exists():
            fail("Skill already exists; import never overwrites existing Skills.")
        with tempfile.TemporaryDirectory(prefix="nexadev-skill-") as tmp:
            staging = Path(tmp) / name
            staging.mkdir()
            for info in infos:
                path = PurePosixPath(info.filename)
                if len(path.parts) < 2:
                    continue
                dest = staging.joinpath(*path.parts[1:])
                dest.parent.mkdir(parents=True, exist_ok=True)
                if info.is_dir():
                    dest.mkdir(parents=True, exist_ok=True)
                else:
                    with z.open(info) as inp, dest.open("xb") as out:
                        shutil.copyfileobj(inp, out)
            version = validate_skill(staging, name)
            target.parent.mkdir(parents=True, exist_ok=True)
            os.replace(staging, target)
        print(f"Imported {name} v{version} into {scope} scope")


def snapshot(scope, name):
    folder = skill_dir(scope, name)
    version = validate_skill(folder, name)
    source = folder / "SKILL.md"
    data = source.read_bytes()
    digest = hashlib.sha256(data).hexdigest()[:12]
    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    version_id = f"{stamp}-{digest}"
    history = folder / ".versions"
    if history.is_symlink():
        fail("Refusing to follow version history symlink.")
    history.mkdir(exist_ok=True)
    dest = history / f"{version_id}.md"
    if not dest.exists():
        dest.write_bytes(data)
        os.chmod(dest, 0o600)
    print(f"Snapshot created: {version_id} (Skill v{version})")


def history(scope, name):
    folder = skill_dir(scope, name)
    validate_skill(folder, name)
    history_dir = folder / ".versions"
    if history_dir.is_symlink():
        fail("Refusing to follow version history symlink.")
    if not history_dir.is_dir():
        print("No snapshots yet.")
        return
    found = False
    for file in sorted(history_dir.glob("*.md")):
        if file.is_symlink() or not file.is_file():
            continue
        found = True
        print(file.stem)
    if not found:
        print("No snapshots yet.")


def rollback(scope, name, version_id, confirmation):
    if confirmation != "RESTORE SKILL VERSION":
        fail("Exact confirmation phrase required; Skill was not changed.")
    if not re.fullmatch(r"[0-9]{8}T[0-9]{6}Z-[a-f0-9]{12}", version_id):
        fail("Invalid version identifier.")
    folder = skill_dir(scope, name)
    validate_skill(folder, name)
    history_dir = folder / ".versions"
    if history_dir.is_symlink():
        fail("Refusing to follow version history symlink.")
    source = history_dir / f"{version_id}.md"
    if source.is_symlink() or not source.is_file():
        fail("Snapshot not found.")
    # Keep the current version recoverable before restoring an older snapshot.
    snapshot(scope, name)
    data = source.read_bytes()
    tmp = folder / "SKILL.md.tmp"
    tmp.write_bytes(data)
    os.replace(tmp, folder / "SKILL.md")
    validate_skill(folder, name)
    print(f"Restored {name} from {version_id}")


def main(args):
    if not args:
        fail("Expected export, import, snapshot, history or rollback.")
    action, *rest = args
    if action == "export" and len(rest) == 3:
        export_skill(*rest)
    elif action == "import" and len(rest) == 2:
        import_skill(*rest)
    elif action == "snapshot" and len(rest) == 2:
        snapshot(*rest)
    elif action == "history" and len(rest) == 2:
        history(*rest)
    elif action == "rollback" and len(rest) == 4:
        rollback(*rest)
    else:
        fail("Usage: skill_archive.py export SCOPE NAME ZIP | import SCOPE ZIP | snapshot SCOPE NAME | history SCOPE NAME | rollback SCOPE NAME VERSION 'RESTORE SKILL VERSION'")


if __name__ == "__main__":
    main(sys.argv[1:])
, front)
    if not name or name.group(1) != expected_name:
        fail("Skill name must match its folder name.")
    if not desc or not desc.group(1).strip() or len(desc.group(1).strip()) > 1024:
        fail("Skill description must contain 1..1024 characters.")
    if not version or not VERSION_RE.fullmatch(version.group(1)):
        fail("Skill version must use semver.")
    return version.group(1)


def export_skill(scope, name, archive):
    folder = skill_dir(scope, name)
    version = validate_skill(folder, name)
    out = Path(archive).expanduser().resolve()
    if folder.resolve() == out or folder.resolve() in out.parents:
        fail("Archive output cannot be inside the Skill folder.")
    out.parent.mkdir(parents=True, exist_ok=True)
    tmp = out.with_name(out.name + ".tmp")
    try:
        with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as z:
            for file in sorted(folder.rglob("*")):
                if file.is_symlink():
                    fail("Skill contains a symlink; export refused.")
                if file.is_file():
                    rel = file.relative_to(folder).as_posix()
                    if rel.startswith("/") or ".." in PurePosixPath(rel).parts:
                        fail("Unsafe Skill path.")
                    z.write(file, f"{name}/{rel}")
        os.replace(tmp, out)
    finally:
        if tmp.exists():
            tmp.unlink()
    print(f"Exported {name} v{version} to {out}")


def import_skill(scope, archive):
    src = Path(archive).expanduser().resolve()
    if not src.is_file():
        fail("Archive file not found.")
    with zipfile.ZipFile(src) as z:
        infos = z.infolist()
        if not infos or len(infos) > MAX_FILES:
            fail("Archive must contain 1..100 entries.")
        total = 0
        names = []
        for info in infos:
            path = PurePosixPath(info.filename)
            if path.is_absolute() or not path.parts or any(x in ("", ".", "..") for x in path.parts):
                fail("Unsafe path in Skill archive.")
            mode = (info.external_attr >> 16) & 0xFFFF
            if mode and (mode & 0o170000) == 0o120000:
                fail("Symlinks are not allowed in Skill archives.")
            total += info.file_size
            if info.file_size > MAX_TOTAL or total > MAX_TOTAL:
                fail("Skill archive exceeds 2 MiB uncompressed.")
            names.append(path.parts[0])
        if len(set(names)) != 1 or not NAME_RE.fullmatch(names[0]):
            fail("Archive must contain exactly one valid Skill folder.")
        name = names[0]
        target = skill_dir(scope, name)
        if target.exists():
            fail("Skill already exists; import never overwrites existing Skills.")
        with tempfile.TemporaryDirectory(prefix="nexadev-skill-") as tmp:
            staging = Path(tmp) / name
            staging.mkdir()
            for info in infos:
                path = PurePosixPath(info.filename)
                if len(path.parts) < 2:
                    continue
                dest = staging.joinpath(*path.parts[1:])
                dest.parent.mkdir(parents=True, exist_ok=True)
                if info.is_dir():
                    dest.mkdir(parents=True, exist_ok=True)
                else:
                    with z.open(info) as inp, dest.open("xb") as out:
                        shutil.copyfileobj(inp, out)
            version = validate_skill(staging, name)
            target.parent.mkdir(parents=True, exist_ok=True)
            os.replace(staging, target)
        print(f"Imported {name} v{version} into {scope} scope")


def snapshot(scope, name):
    folder = skill_dir(scope, name)
    version = validate_skill(folder, name)
    source = folder / "SKILL.md"
    data = source.read_bytes()
    digest = hashlib.sha256(data).hexdigest()[:12]
    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    version_id = f"{stamp}-{digest}"
    history = folder / ".versions"
    if history.is_symlink():
        fail("Refusing to follow version history symlink.")
    history.mkdir(exist_ok=True)
    dest = history / f"{version_id}.md"
    if not dest.exists():
        dest.write_bytes(data)
        os.chmod(dest, 0o600)
    print(f"Snapshot created: {version_id} (Skill v{version})")


def history(scope, name):
    folder = skill_dir(scope, name)
    validate_skill(folder, name)
    history_dir = folder / ".versions"
    if history_dir.is_symlink():
        fail("Refusing to follow version history symlink.")
    if not history_dir.is_dir():
        print("No snapshots yet.")
        return
    found = False
    for file in sorted(history_dir.glob("*.md")):
        if file.is_symlink() or not file.is_file():
            continue
        found = True
        print(file.stem)
    if not found:
        print("No snapshots yet.")


def rollback(scope, name, version_id, confirmation):
    if confirmation != "RESTORE SKILL VERSION":
        fail("Exact confirmation phrase required; Skill was not changed.")
    if not re.fullmatch(r"[0-9]{8}T[0-9]{6}Z-[a-f0-9]{12}", version_id):
        fail("Invalid version identifier.")
    folder = skill_dir(scope, name)
    validate_skill(folder, name)
    history_dir = folder / ".versions"
    if history_dir.is_symlink():
        fail("Refusing to follow version history symlink.")
    source = history_dir / f"{version_id}.md"
    if source.is_symlink() or not source.is_file():
        fail("Snapshot not found.")
    # Keep the current version recoverable before restoring an older snapshot.
    snapshot(scope, name)
    data = source.read_bytes()
    tmp = folder / "SKILL.md.tmp"
    tmp.write_bytes(data)
    os.replace(tmp, folder / "SKILL.md")
    validate_skill(folder, name)
    print(f"Restored {name} from {version_id}")


def main(args):
    if not args:
        fail("Expected export, import, snapshot, history or rollback.")
    action, *rest = args
    if action == "export" and len(rest) == 3:
        export_skill(*rest)
    elif action == "import" and len(rest) == 2:
        import_skill(*rest)
    elif action == "snapshot" and len(rest) == 2:
        snapshot(*rest)
    elif action == "history" and len(rest) == 2:
        history(*rest)
    elif action == "rollback" and len(rest) == 4:
        rollback(*rest)
    else:
        fail("Usage: skill_archive.py export SCOPE NAME ZIP | import SCOPE ZIP | snapshot SCOPE NAME | history SCOPE NAME | rollback SCOPE NAME VERSION 'RESTORE SKILL VERSION'")


if __name__ == "__main__":
    main(sys.argv[1:])
, front)
    desc = re.search(r"(?m)^description:\s*(.+)$", front)
    version = re.search(r"(?m)^version:\s*['\"]?([0-9]+\.[0-9]+\.[0-9]+)['\"]?\s*$", front)
    if not name or name.group(1) != expected_name:
        fail("Skill name must match its folder name.")
    if not desc or not desc.group(1).strip() or len(desc.group(1).strip()) > 1024:
        fail("Skill description must contain 1..1024 characters.")
    if not version or not VERSION_RE.fullmatch(version.group(1)):
        fail("Skill version must use semver.")
    return version.group(1)


def export_skill(scope, name, archive):
    folder = skill_dir(scope, name)
    version = validate_skill(folder, name)
    out = Path(archive).expanduser().resolve()
    if folder.resolve() == out or folder.resolve() in out.parents:
        fail("Archive output cannot be inside the Skill folder.")
    out.parent.mkdir(parents=True, exist_ok=True)
    tmp = out.with_name(out.name + ".tmp")
    try:
        with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as z:
            for file in sorted(folder.rglob("*")):
                if file.is_symlink():
                    fail("Skill contains a symlink; export refused.")
                if file.is_file():
                    rel = file.relative_to(folder).as_posix()
                    if rel.startswith("/") or ".." in PurePosixPath(rel).parts:
                        fail("Unsafe Skill path.")
                    z.write(file, f"{name}/{rel}")
        os.replace(tmp, out)
    finally:
        if tmp.exists():
            tmp.unlink()
    print(f"Exported {name} v{version} to {out}")


def import_skill(scope, archive):
    src = Path(archive).expanduser().resolve()
    if not src.is_file():
        fail("Archive file not found.")
    with zipfile.ZipFile(src) as z:
        infos = z.infolist()
        if not infos or len(infos) > MAX_FILES:
            fail("Archive must contain 1..100 entries.")
        total = 0
        names = []
        for info in infos:
            path = PurePosixPath(info.filename)
            if path.is_absolute() or not path.parts or any(x in ("", ".", "..") for x in path.parts):
                fail("Unsafe path in Skill archive.")
            mode = (info.external_attr >> 16) & 0xFFFF
            if mode and (mode & 0o170000) == 0o120000:
                fail("Symlinks are not allowed in Skill archives.")
            total += info.file_size
            if info.file_size > MAX_TOTAL or total > MAX_TOTAL:
                fail("Skill archive exceeds 2 MiB uncompressed.")
            names.append(path.parts[0])
        if len(set(names)) != 1 or not NAME_RE.fullmatch(names[0]):
            fail("Archive must contain exactly one valid Skill folder.")
        name = names[0]
        target = skill_dir(scope, name)
        if target.exists():
            fail("Skill already exists; import never overwrites existing Skills.")
        with tempfile.TemporaryDirectory(prefix="nexadev-skill-") as tmp:
            staging = Path(tmp) / name
            staging.mkdir()
            for info in infos:
                path = PurePosixPath(info.filename)
                if len(path.parts) < 2:
                    continue
                dest = staging.joinpath(*path.parts[1:])
                dest.parent.mkdir(parents=True, exist_ok=True)
                if info.is_dir():
                    dest.mkdir(parents=True, exist_ok=True)
                else:
                    with z.open(info) as inp, dest.open("xb") as out:
                        shutil.copyfileobj(inp, out)
            version = validate_skill(staging, name)
            target.parent.mkdir(parents=True, exist_ok=True)
            os.replace(staging, target)
        print(f"Imported {name} v{version} into {scope} scope")


def snapshot(scope, name):
    folder = skill_dir(scope, name)
    version = validate_skill(folder, name)
    source = folder / "SKILL.md"
    data = source.read_bytes()
    digest = hashlib.sha256(data).hexdigest()[:12]
    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    version_id = f"{stamp}-{digest}"
    history = folder / ".versions"
    if history.is_symlink():
        fail("Refusing to follow version history symlink.")
    history.mkdir(exist_ok=True)
    dest = history / f"{version_id}.md"
    if not dest.exists():
        dest.write_bytes(data)
        os.chmod(dest, 0o600)
    print(f"Snapshot created: {version_id} (Skill v{version})")


def history(scope, name):
    folder = skill_dir(scope, name)
    validate_skill(folder, name)
    history_dir = folder / ".versions"
    if history_dir.is_symlink():
        fail("Refusing to follow version history symlink.")
    if not history_dir.is_dir():
        print("No snapshots yet.")
        return
    found = False
    for file in sorted(history_dir.glob("*.md")):
        if file.is_symlink() or not file.is_file():
            continue
        found = True
        print(file.stem)
    if not found:
        print("No snapshots yet.")


def rollback(scope, name, version_id, confirmation):
    if confirmation != "RESTORE SKILL VERSION":
        fail("Exact confirmation phrase required; Skill was not changed.")
    if not re.fullmatch(r"[0-9]{8}T[0-9]{6}Z-[a-f0-9]{12}", version_id):
        fail("Invalid version identifier.")
    folder = skill_dir(scope, name)
    validate_skill(folder, name)
    history_dir = folder / ".versions"
    if history_dir.is_symlink():
        fail("Refusing to follow version history symlink.")
    source = history_dir / f"{version_id}.md"
    if source.is_symlink() or not source.is_file():
        fail("Snapshot not found.")
    # Keep the current version recoverable before restoring an older snapshot.
    snapshot(scope, name)
    data = source.read_bytes()
    tmp = folder / "SKILL.md.tmp"
    tmp.write_bytes(data)
    os.replace(tmp, folder / "SKILL.md")
    validate_skill(folder, name)
    print(f"Restored {name} from {version_id}")


def main(args):
    if not args:
        fail("Expected export, import, snapshot, history or rollback.")
    action, *rest = args
    if action == "export" and len(rest) == 3:
        export_skill(*rest)
    elif action == "import" and len(rest) == 2:
        import_skill(*rest)
    elif action == "snapshot" and len(rest) == 2:
        snapshot(*rest)
    elif action == "history" and len(rest) == 2:
        history(*rest)
    elif action == "rollback" and len(rest) == 4:
        rollback(*rest)
    else:
        fail("Usage: skill_archive.py export SCOPE NAME ZIP | import SCOPE ZIP | snapshot SCOPE NAME | history SCOPE NAME | rollback SCOPE NAME VERSION 'RESTORE SKILL VERSION'")


if __name__ == "__main__":
    main(sys.argv[1:])
, front)
    if not name or name.group(1) != expected_name:
        fail("Skill name must match its folder name.")
    if not desc or not desc.group(1).strip() or len(desc.group(1).strip()) > 1024:
        fail("Skill description must contain 1..1024 characters.")
    if not version or not VERSION_RE.fullmatch(version.group(1)):
        fail("Skill version must use semver.")
    return version.group(1)


def export_skill(scope, name, archive):
    folder = skill_dir(scope, name)
    version = validate_skill(folder, name)
    out = Path(archive).expanduser().resolve()
    if folder.resolve() == out or folder.resolve() in out.parents:
        fail("Archive output cannot be inside the Skill folder.")
    out.parent.mkdir(parents=True, exist_ok=True)
    tmp = out.with_name(out.name + ".tmp")
    try:
        with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as z:
            for file in sorted(folder.rglob("*")):
                if file.is_symlink():
                    fail("Skill contains a symlink; export refused.")
                if file.is_file():
                    rel = file.relative_to(folder).as_posix()
                    if rel.startswith("/") or ".." in PurePosixPath(rel).parts:
                        fail("Unsafe Skill path.")
                    z.write(file, f"{name}/{rel}")
        os.replace(tmp, out)
    finally:
        if tmp.exists():
            tmp.unlink()
    print(f"Exported {name} v{version} to {out}")


def import_skill(scope, archive):
    src = Path(archive).expanduser().resolve()
    if not src.is_file():
        fail("Archive file not found.")
    with zipfile.ZipFile(src) as z:
        infos = z.infolist()
        if not infos or len(infos) > MAX_FILES:
            fail("Archive must contain 1..100 entries.")
        total = 0
        names = []
        for info in infos:
            path = PurePosixPath(info.filename)
            if path.is_absolute() or not path.parts or any(x in ("", ".", "..") for x in path.parts):
                fail("Unsafe path in Skill archive.")
            mode = (info.external_attr >> 16) & 0xFFFF
            if mode and (mode & 0o170000) == 0o120000:
                fail("Symlinks are not allowed in Skill archives.")
            total += info.file_size
            if info.file_size > MAX_TOTAL or total > MAX_TOTAL:
                fail("Skill archive exceeds 2 MiB uncompressed.")
            names.append(path.parts[0])
        if len(set(names)) != 1 or not NAME_RE.fullmatch(names[0]):
            fail("Archive must contain exactly one valid Skill folder.")
        name = names[0]
        target = skill_dir(scope, name)
        if target.exists():
            fail("Skill already exists; import never overwrites existing Skills.")
        with tempfile.TemporaryDirectory(prefix="nexadev-skill-") as tmp:
            staging = Path(tmp) / name
            staging.mkdir()
            for info in infos:
                path = PurePosixPath(info.filename)
                if len(path.parts) < 2:
                    continue
                dest = staging.joinpath(*path.parts[1:])
                dest.parent.mkdir(parents=True, exist_ok=True)
                if info.is_dir():
                    dest.mkdir(parents=True, exist_ok=True)
                else:
                    with z.open(info) as inp, dest.open("xb") as out:
                        shutil.copyfileobj(inp, out)
            version = validate_skill(staging, name)
            target.parent.mkdir(parents=True, exist_ok=True)
            os.replace(staging, target)
        print(f"Imported {name} v{version} into {scope} scope")


def snapshot(scope, name):
    folder = skill_dir(scope, name)
    version = validate_skill(folder, name)
    source = folder / "SKILL.md"
    data = source.read_bytes()
    digest = hashlib.sha256(data).hexdigest()[:12]
    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    version_id = f"{stamp}-{digest}"
    history = folder / ".versions"
    if history.is_symlink():
        fail("Refusing to follow version history symlink.")
    history.mkdir(exist_ok=True)
    dest = history / f"{version_id}.md"
    if not dest.exists():
        dest.write_bytes(data)
        os.chmod(dest, 0o600)
    print(f"Snapshot created: {version_id} (Skill v{version})")


def history(scope, name):
    folder = skill_dir(scope, name)
    validate_skill(folder, name)
    history_dir = folder / ".versions"
    if history_dir.is_symlink():
        fail("Refusing to follow version history symlink.")
    if not history_dir.is_dir():
        print("No snapshots yet.")
        return
    found = False
    for file in sorted(history_dir.glob("*.md")):
        if file.is_symlink() or not file.is_file():
            continue
        found = True
        print(file.stem)
    if not found:
        print("No snapshots yet.")


def rollback(scope, name, version_id, confirmation):
    if confirmation != "RESTORE SKILL VERSION":
        fail("Exact confirmation phrase required; Skill was not changed.")
    if not re.fullmatch(r"[0-9]{8}T[0-9]{6}Z-[a-f0-9]{12}", version_id):
        fail("Invalid version identifier.")
    folder = skill_dir(scope, name)
    validate_skill(folder, name)
    history_dir = folder / ".versions"
    if history_dir.is_symlink():
        fail("Refusing to follow version history symlink.")
    source = history_dir / f"{version_id}.md"
    if source.is_symlink() or not source.is_file():
        fail("Snapshot not found.")
    # Keep the current version recoverable before restoring an older snapshot.
    snapshot(scope, name)
    data = source.read_bytes()
    tmp = folder / "SKILL.md.tmp"
    tmp.write_bytes(data)
    os.replace(tmp, folder / "SKILL.md")
    validate_skill(folder, name)
    print(f"Restored {name} from {version_id}")


def main(args):
    if not args:
        fail("Expected export, import, snapshot, history or rollback.")
    action, *rest = args
    if action == "export" and len(rest) == 3:
        export_skill(*rest)
    elif action == "import" and len(rest) == 2:
        import_skill(*rest)
    elif action == "snapshot" and len(rest) == 2:
        snapshot(*rest)
    elif action == "history" and len(rest) == 2:
        history(*rest)
    elif action == "rollback" and len(rest) == 4:
        rollback(*rest)
    else:
        fail("Usage: skill_archive.py export SCOPE NAME ZIP | import SCOPE ZIP | snapshot SCOPE NAME | history SCOPE NAME | rollback SCOPE NAME VERSION 'RESTORE SKILL VERSION'")


if __name__ == "__main__":
    main(sys.argv[1:])
