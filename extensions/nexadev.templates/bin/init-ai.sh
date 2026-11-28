#!/bin/sh
# Create reviewable project-level AI instructions and an optional MCP config example.
set -eu
skill_dir=".claude/skills/nexadev-project"
if [ -e "$skill_dir" ] || [ -e ".mcp.json.example" ] || [ -e "AGENTS.md" ]; then
  echo "AI project files already exist. Nothing was overwritten; review them manually." >&2
  exit 3
fi
mkdir -p "$skill_dir"
cat > AGENTS.md <<'EOF'
# Project instructions

- Inspect the existing project structure and conventions before editing.
- Explain a short plan before making multi-file changes.
- Keep changes scoped to the requested task and current workspace.
- Never read, print, commit or transmit secrets, tokens, private keys or .env values.
- Ask before deleting files, changing dependencies, running network commands, deploying, or modifying Git history.
- Prefer small patches. Run the project's relevant tests and report exact commands and results.
- If a test cannot run, explain why instead of claiming it passed.
EOF
cat > "$skill_dir/SKILL.md" <<'EOF'
---
name: nexadev-project
description: Safe project workflow for understanding, editing, testing and reviewing this repository.
---

# NexaDev project workflow

1. Read the README and package/build manifests before proposing changes.
2. Search the workspace for relevant code and tests. Do not assume files exist.
3. Present a concise plan for multi-file changes.
4. Read only files needed for the task; never inspect .env files, credentials, private keys or token stores.
5. Make the smallest coherent patch and explain each changed file.
6. Ask the user before deleting data, adding dependencies, executing network actions, deploying, or rewriting Git history.
7. Run focused tests first, then the project's full test suite when practical.
8. Review the final diff for unrelated edits, secrets, generated files and accidental binary changes.
9. Report test commands and their actual exit status. Never invent successful checks.
EOF
cat > .mcp.json.example <<'EOF'
{
  "mcpServers": {
    "project-files-example": {
      "command": "npx",
      "args": [
        "--yes",
        "@modelcontextprotocol/server-filesystem",
        "."
      ]
    }
  }
}
EOF
cat <<'EOF'
Created:
- AGENTS.md: repository-wide assistant instructions.
- .claude/skills/nexadev-project/SKILL.md: a Claude Code project skill.
- .mcp.json.example: optional MCP filesystem-server example scoped to the current project.

The MCP example is not active. Review its command and permissions before renaming it to .mcp.json.
This template does not add an MCP runtime to NexaDev Studio itself.
EOF
