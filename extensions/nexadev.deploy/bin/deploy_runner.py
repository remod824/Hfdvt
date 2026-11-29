#!/usr/bin/env python3
"""Runs approved deploy CLIs, stores bounded redacted logs, and exports only sanitized logs."""
import os, re, shutil, subprocess, sys, time, uuid
from pathlib import Path

MAX_LOG_BYTES = 2 * 1024 * 1024
MAX_LINE_BYTES = 256 * 1024
KEEP_LOGS = 10

def fail(message, code=2):
    print(message, file=sys.stderr)
    raise SystemExit(code)

def log_directory():
    home = Path.home()
    state = home / ".nexadev"
    if state.is_symlink():
        fail("Refusing to use a symlinked NexaDev state directory")
    state.mkdir(mode=0o700, parents=True, exist_ok=True)
    logs = state / "deploy-logs"
    if logs.is_symlink():
        fail("Refusing to use a symlinked deployment log directory")
    logs.mkdir(mode=0o700, exist_ok=True)
    os.chmod(state, 0o700)
    os.chmod(logs, 0o700)
    return logs

def redact(text, secrets):
    for secret in secrets:
        if secret:
            text = text.replace(secret, "[REDACTED]")
    text = re.sub(r"(?i)(authorization\s*[:=]\s*bearer\s+)[^\s,;]+", r"\1[REDACTED]", text)
    text = re.sub(r"(?i)((?:vercel_token|cloudflare_api_token|api_token|access_token|x-api-key)\s*[:=]\s*)[^\s,;]+", r"\1[REDACTED]", text)
    text = re.sub(r"(?i)(set-cookie\s*[:=]\s*)[^;\r\n]+", r"\1[REDACTED]", text)
    text = re.sub(r'(?i)("(?:token|apiKey|access_token)"\s*:\s*")[^"]*(")', r"\1[REDACTED]\2", text)
    return text

def rotate(directory):
    logs = sorted((p for p in directory.glob("deploy-*.log") if p.is_file() and not p.is_symlink()),
                  key=lambda p: p.stat().st_mtime, reverse=True)
    for old in logs[KEEP_LOGS:]:
        old.unlink()

def run(command):
    if not command:
        fail("No deployment command supplied")
    directory = log_directory()
    log_path = directory / f"deploy-{int(time.time())}-{uuid.uuid4().hex[:8]}.log"
    secrets = [os.environ.get(name, "") for name in
               ("VERCEL_TOKEN", "CLOUDFLARE_API_TOKEN", "CLOUDFLARE_ACCOUNT_ID")]
    fd = os.open(log_path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    process = None
    written = 0
    truncated = False
    try:
        process = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                   env=os.environ.copy(), shell=False)
        with os.fdopen(fd, "wb") as log:
            while True:
                raw = process.stdout.readline(MAX_LINE_BYTES + 1)
                if not raw:
                    break
                if len(raw) > MAX_LINE_BYTES:
                    raw = raw[:MAX_LINE_BYTES] + b" [line truncated]\n"
                line = redact(raw.decode("utf-8", "replace"), secrets)
                encoded = line.encode("utf-8")
                if written < MAX_LOG_BYTES:
                    allowed = encoded[:MAX_LOG_BYTES - written]
                    log.write(allowed)
                    written += len(allowed)
                    if len(allowed) != len(encoded):
                        truncated = True
                else:
                    truncated = True
                sys.stdout.write(line)
                sys.stdout.flush()
            if truncated:
                notice = b"\n[Deployment log truncated at 2 MiB]\n"
                log.write(notice)
                sys.stdout.write(notice.decode())
            log.flush()
            os.fsync(log.fileno())
        code = process.wait()
    except Exception:
        if process is not None and process.poll() is None:
            process.terminate()
            process.wait(timeout=3)
        try:
            os.close(fd)
        except OSError:
            pass
        raise
    rotate(directory)
    print(f"Sanitized deployment log saved: {log_path}")
    return code

def list_logs():
    directory = log_directory()
    logs = sorted((p for p in directory.glob("deploy-*.log") if p.is_file() and not p.is_symlink()),
                  key=lambda p: p.stat().st_mtime, reverse=True)
    if not logs:
        print("No deployment logs.")
        return
    for path in logs:
        print(f"{path.name} ({path.stat().st_size} bytes)")

def export_last(destination):
    directory = log_directory()
    logs = sorted((p for p in directory.glob("deploy-*.log") if p.is_file() and not p.is_symlink()),
                  key=lambda p: p.stat().st_mtime, reverse=True)
    if not logs:
        fail("No deployment log is available to export")
    relative = Path(destination)
    if not destination or relative.is_absolute() or any(part in ("..", "") for part in relative.parts):
        fail("Export path must be relative to the workspace")
    root = Path.cwd().resolve()
    target = root / relative
    parent = target.parent.resolve()
    try:
        parent.relative_to(root)
    except ValueError:
        fail("Export path resolves outside the workspace")
    if not parent.is_dir() or target.exists() or target.is_symlink() or target.parent.is_symlink():
        fail("Export target already exists or uses a symbolic link")
    fd = os.open(target, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "wb") as output, logs[0].open("rb") as source:
        shutil.copyfileobj(source, output, length=64 * 1024)
    print(f"Exported sanitized deployment log to {target.relative_to(root)}")

def main():
    if len(sys.argv) >= 3 and sys.argv[1] == "run" and sys.argv[2] == "--":
        raise SystemExit(run(sys.argv[3:]))
    if len(sys.argv) == 2 and sys.argv[1] == "list":
        list_logs()
    elif len(sys.argv) == 3 and sys.argv[1] == "export-last":
        export_last(sys.argv[2])
    else:
        fail("Usage: deploy_runner.py run -- COMMAND... | list | export-last WORKSPACE_RELATIVE_PATH")

if __name__ == "__main__":
    main()
