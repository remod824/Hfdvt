#!/bin/sh
# Generate a starter project inside the currently opened workspace.
set -eu
kind=${1:-}
name=${2:-}
case "$name" in
  ""|.|..|/*|*/*|*\\*|*[!A-Za-z0-9._-]*)
    echo "Invalid folder name. Use letters, digits, dot, underscore or dash; no paths." >&2
    exit 2
    ;;
esac
case "$name" in
  .* ) echo "Folder name must start with a letter or digit." >&2; exit 2 ;;
esac
[ ! -e "$name" ] || { echo "Target already exists: $name" >&2; exit 3; }
case "$kind" in
  html)
    mkdir "$name"
    cat > "$name/index.html" <<'EOF'
<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>My app</title><link rel="stylesheet" href="style.css"></head>
<body><main><h1>Hello, NexaDev!</h1><p>Your project is ready.</p></main><script src="app.js"></script></body></html>
EOF
    printf 'body { font-family: system-ui, sans-serif; margin: 3rem; }\n' > "$name/style.css"
    printf 'console.log("NexaDev project ready");\n' > "$name/app.js"
    ;;
  react|vue|svelte)
    command -v npm >/dev/null 2>&1 || { echo "Node.js/npm is missing. Create a Node.js environment first." >&2; exit 4; }
    npm create vite@latest "$name" -- --template "$kind" --no-interactive
    npm install --prefix "$name"
    ;;
  next)
    command -v npx >/dev/null 2>&1 || { echo "Node.js/npm is missing. Create a Node.js environment first." >&2; exit 4; }
    npx --yes create-next-app@latest "$name" --yes --typescript --eslint --app --src-dir --use-npm --no-tailwind --no-import-alias
    ;;
  express)
    command -v npm >/dev/null 2>&1 || { echo "Node.js/npm is missing. Create a Node.js environment first." >&2; exit 4; }
    mkdir "$name"
    cd "$name"
    npm init -y >/dev/null
    npm install express
    mkdir src
    cat > src/index.js <<'EOF'
const express = require("express");
const app = express();
app.use(express.json());
app.get("/", (_req, res) => res.json({ ok: true, app: "NexaDev Express API" }));
const port = process.env.PORT || 3000;
app.listen(port, "0.0.0.0", () => console.log(`API listening on ${port}`));
EOF
    npm pkg set scripts.start="node src/index.js"
    ;;
  nest)
    command -v npx >/dev/null 2>&1 || { echo "Node.js/npm is missing. Create a Node.js environment first." >&2; exit 4; }
    npx --yes @nestjs/cli new "$name" --package-manager npm --skip-git --strict --skip-install
    npm install --prefix "$name"
    ;;
  go)
    command -v go >/dev/null 2>&1 || { echo "Go is missing. Install Go in the Linux environment first." >&2; exit 4; }
    mkdir "$name"
    cd "$name"
    go mod init "example.com/$name"
    cat > main.go <<'EOF'
package main

import "fmt"

func main() {
    fmt.Println("Hello, NexaDev!")
}
EOF
    gofmt -w main.go
    ;;
  *) echo "Unknown template: $kind" >&2; exit 2 ;;
esac
printf 'Created %s project in %s\n' "$kind" "$name"
