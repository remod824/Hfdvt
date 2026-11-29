#!/usr/bin/env python3
"""Privacy-conscious saved API request definitions and repeatable checks."""
import json
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path
from urllib.parse import urlsplit

ROOT = Path.home() / ".nexadev" / "api-collections"
NAME = re.compile(r"^[a-z0-9][a-z0-9_-]{0,47}$")
METHODS = {"GET", "POST", "PUT", "PATCH", "DELETE", "HEAD"}
MAX_FILE = 256 * 1024
MAX_ITEMS = 100


def fail(message, code=2):
    print(message, file=sys.stderr)
    raise SystemExit(code)


def validate(item):
    if not isinstance(item, dict):
        fail("Collection entry must be an object.")
    name = item.get("name")
    method = item.get("method")
    url = item.get("url")
    status = item.get("expectedStatus", 0)
    contains = item.get("expectedContains", "")
    if not isinstance(name, str) or not NAME.fullmatch(name):
        fail("Invalid collection request name.")
    if method not in METHODS:
        fail(f"{name}: unsupported HTTP method.")
    if not isinstance(url, str) or len(url) > 4096 or any(ord(c) < 32 for c in url):
        fail(f"{name}: invalid URL.")
    parsed = urlsplit(url)
    if parsed.scheme not in ("http", "https") or not parsed.hostname or parsed.username or parsed.password or parsed.query or parsed.fragment:
        fail(f"{name}: use an HTTP(S) URL without credentials, query or fragment; enter query values when running.")
    try:
        if parsed.port is not None and not 1 <= parsed.port <= 65535:
            fail(f"{name}: invalid port.")
    except ValueError:
        fail(f"{name}: invalid port.")
    if not isinstance(status, int) or isinstance(status, bool) or status not in (0, *range(100, 600)):
        fail(f"{name}: expected status must be 0 or an HTTP status code.")
    if not isinstance(contains, str) or len(contains) > 256 or any(ord(c) < 32 for c in contains):
        fail(f"{name}: expected body text must be at most 256 printable characters.")
    return {"name": name, "method": method, "url": url, "expectedStatus": status, "expectedContains": contains}


def read_all():
    if ROOT.parent.is_symlink() or ROOT.is_symlink():
        fail("Refusing to use a symlinked API collection directory.")
    if not ROOT.exists():
        return {}
    if ROOT.is_symlink() or not ROOT.is_dir():
        fail("Collection directory is not a regular directory.")
    result = {}
    for file in ROOT.glob("*.json"):
        if file.is_symlink() or not file.is_file():
            fail("Collection store contains an unsafe entry.")
        if file.stat().st_size > 8192:
            fail("A saved request exceeds the 8 KiB limit.")
        data = json.loads(file.read_text(encoding="utf-8"))
        item = validate(data)
        if file.stem != item["name"] or item["name"] in result:
            fail("Collection filename/name mismatch or duplicate.")
        result[item["name"]] = item
    return result


def write_all(items, names):
    if ROOT.parent.is_symlink() or ROOT.is_symlink():
        fail("Refusing to use a symlinked API collection directory.")
    ROOT.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    os.chmod(ROOT.parent, 0o700)
    ROOT.mkdir(mode=0o700, exist_ok=True)
    if ROOT.parent.is_symlink() or ROOT.is_symlink() or not ROOT.is_dir():
        fail("Collection directory cannot be a symlink.")
    os.chmod(ROOT, 0o700)
    stage = Path(tempfile.mkdtemp(prefix=".import-", dir=ROOT))
    installed = []
    if len(set(names)) != len(names) or len(names) > MAX_ITEMS:
        fail("Collection write contains duplicate or excessive request names.")
    try:
        for name in names:
            if name not in items or not NAME.fullmatch(name):
                fail("Invalid request name in collection write.")
            target = ROOT / f"{name}.json"
            if target.exists() or target.is_symlink():
                fail(f"Refusing to overwrite existing request '{name}'.")
            staged = stage / f"{name}.json"
            fd = os.open(staged, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(fd, "w", encoding="utf-8") as out:
                json.dump(items[name], out, ensure_ascii=False, indent=2)
                out.write("\n")
                out.flush()
                os.fsync(out.fileno())
        for name in names:
            target = ROOT / f"{name}.json"
            if target.exists() or target.is_symlink():
                fail(f"Request '{name}' appeared while the collection was being saved.")
            os.link(stage / f"{name}.json", target)
            installed.append(target)
            (stage / f"{name}.json").unlink()
    except BaseException:
        for target in installed:
            try:
                target.unlink()
            except OSError:
                pass
        raise
    finally:
        for child in stage.iterdir():
            child.unlink()
        stage.rmdir()


def main(args):
    if not args:
        fail("Expected save, list, delete, run, export or import.")
    action, *rest = args
    items = read_all()
    if action == "save" and len(rest) == 5:
        name, method, url, status, contains = rest
        if name in items:
            fail("Request already exists; delete it before saving a replacement.")
        try:
            expected = int(status)
        except ValueError:
            fail("Expected status must be 0 or a number from 100 to 599.")
        item = validate({"name": name, "method": method.upper(), "url": url, "expectedStatus": expected, "expectedContains": contains})
        items[name] = item
        write_all(items, [name])
        print(f"Saved request '{name}'. Header, query and body values are intentionally entered only when running.")
    elif action == "list" and not rest:
        if not items:
            print("No saved API requests.")
        for item in sorted(items.values(), key=lambda x: x["name"]):
            expected = f"HTTP {item['expectedStatus']}" if item["expectedStatus"] else "no status assertion"
            print(f"{item['name']}: {item['method']} {item['url']} ({expected})")
    elif action == "delete" and len(rest) == 2:
        name, confirm = rest
        if confirm != "DELETE API REQUEST":
            fail("Exact confirmation phrase required; request was not deleted.")
        if name not in items:
            fail("Saved request not found.")
        del items[name]
        (ROOT / f"{name}.json").unlink()
        print(f"Deleted request '{name}'.")
    elif action == "run" and len(rest) == 4:
        name, headers, query, body = rest
        if name not in items:
            fail("Saved request not found.")
        item = items[name]
        request = Path(__file__).with_name("request.sh")
        # Never put runtime credentials, query values or bodies in the child argv.
        # The private directory is mode 0700 and each input file is mode 0600.
        with tempfile.TemporaryDirectory(prefix="nexadev-api-input-") as private_dir:
            private = Path(private_dir)
            os.chmod(private, 0o700)
            for key, value in (("headers", headers), ("query", query), ("body", body)):
                target = private / key
                fd = os.open(target, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
                with os.fdopen(fd, "w", encoding="utf-8") as stream:
                    stream.write(value)
            try:
                result = subprocess.run(
                    ["sh", str(request), item["method"], item["url"], "", "", "", "--input-files", str(private)],
                    text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=75,
                    check=False,
                )
            except subprocess.TimeoutExpired:
                fail("API request exceeded 75 seconds.", 124)
        sys.stdout.write(result.stdout)
        if result.stderr:
            sys.stderr.write(result.stderr)
        if result.returncode:
            raise SystemExit(result.returncode)
        match = re.search(r"(?m)^HTTP_STATUS=(\d+)$", result.stdout)
        if not match:
            fail("Request completed without a readable HTTP status.", 1)
        actual = int(match.group(1))
        if item["expectedStatus"] and actual != item["expectedStatus"]:
            fail(f"Assertion failed: expected HTTP {item['expectedStatus']}, received {actual}.", 1)
        body_marker = "=== BODY (first 200 KB; JSON formatted when possible) ===" + chr(10)
        body_section = result.stdout.split(body_marker, 1)
        if len(body_section) != 2:
            fail("Request completed without a readable response body.", 1)
        response_body = body_section[1]
        if item["expectedContains"] and item["expectedContains"] not in response_body:
            fail("Assertion failed: expected response body text was not found.", 1)
        print("API request assertions passed.")
    elif action == "export" and len(rest) == 1:
        out = Path(rest[0]).expanduser()
        payload = json.dumps({"format": "nexadev-api-collection-v1", "requests": list(items.values())}, ensure_ascii=False, indent=2).encode()
        if len(payload) > MAX_FILE:
            fail("Export exceeds 256 KiB.")
        out.parent.mkdir(parents=True, exist_ok=True)
        if out.is_symlink():
            fail("Refusing to overwrite a symlink.")
        tmp = out.with_name(out.name + ".tmp")
        try:
            tmp.write_bytes(payload)
            os.chmod(tmp, 0o600)
            os.replace(tmp, out)
        finally:
            if tmp.exists():
                tmp.unlink()
        print(f"Exported {len(items)} request(s) to {out}.")
    elif action == "import" and len(rest) == 1:
        src = Path(rest[0]).expanduser()
        if src.is_symlink() or not src.is_file() or src.stat().st_size > MAX_FILE:
            fail("Import file is missing, unsafe or larger than 256 KiB.")
        data = json.loads(src.read_text(encoding="utf-8"))
        if not isinstance(data, dict) or data.get("format") != "nexadev-api-collection-v1" or not isinstance(data.get("requests"), list):
            fail("Unsupported API collection format.")
        if len(data["requests"]) > MAX_ITEMS:
            fail("A collection may contain at most 100 requests.")
        imported = [validate(x) for x in data["requests"]]
        names = [x["name"] for x in imported]
        if len(set(names)) != len(names) or any(x in items for x in names):
            fail("Import contains duplicate or existing request names; no data was changed.")
        items.update({x["name"]: x for x in imported})
        write_all(items, names)
        print(f"Imported {len(imported)} request(s).")
    else:
        fail("Usage: api_collections.py save NAME METHOD URL EXPECTED_STATUS EXPECTED_TEXT | list | delete NAME 'DELETE API REQUEST' | run NAME HEADERS QUERY BODY | export FILE | import FILE")


if __name__ == "__main__":
    main(sys.argv[1:])
