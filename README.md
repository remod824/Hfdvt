# NexaDev Studio

An independently branded Android development environment built from the open-source
[easyIDE](https://github.com/ravibh5522/easyIDE) project.

## Foundation

The Android app is based on easyIDE: on-device Ubuntu via PRoot, a PTY terminal,
project/file explorer, tabbed editor, syntax highlighting, language servers, Git UI,
themes and declarative extension packs. PRoot is a Linux userland, not a security
boundary.

## Current NexaDev additions

- Reproducible upstream checkout pinned to a fixed commit, NexaDev package ID, app label
  and original launcher icon.
- Go toolchain preset and project templates for HTML/CSS/JS, React/Vite, Vue/Vite,
  Svelte/Vite, Next.js, Express, NestJS and Go.
- API Workbench with HTTP methods, multi-line headers, query parameters, bounded and
  formatted JSON responses, and local history that excludes query values, headers and bodies.
- Preview process manager with listener verification, port-collision checks, process-group
  cleanup and PID-reuse protection.
- Vercel and Cloudflare Pages deployment commands with exact typed confirmation and
  workspace-bounded output directories.
- NexaDev Skills Manager for project/user-scoped Markdown Skills, validated ZIP import/export, version snapshots and confirmation-gated rollback.
- Initial MCP configuration registry for project-local `.mcp.json` entries. It writes
  configuration only; it is not an MCP client/runtime.
- Project-level AI instructions and a CLI-based agent sample. It is not yet a full
  integrated AI coding agent and requires a separately configured provider/CLI.

## Remaining work

- First-run runtime progress, integrity checks, recovery/upgrade controls and arm64 device verification.
- AI agent still needs project indexing, plan preview, multi-file diff/checkpoints, request cancellation, token/cost accounting and on-device verification.
- Embedded WebView preview, hot reload UI, Android lifecycle cleanup and device testing.
- API request collections, import/export, encrypted environment profiles and repeatable tests.
- GitHub OAuth/device flow, merge-conflict editor and credential-recovery device tests.
- Native MCP transport/runtime, tool discovery, per-tool approval prompts and runtime allowlists.
- Skills registry/import-export, version history/rollback and per-agent scope grants.
- Accessibility, localization, low-memory, crash recovery, backup/restore and migration tests.

See [the parity tracker](docs/POLYDEV-PARITY.md) for implementation status and release gates.
A feature is not marked complete until code, automated tests and device verification exist.
No zero-bug claim is made.

## Build and verification

GitHub Actions checks the build recipe and extensions, runs smoke tests, Android unit tests
and Android lint. APK compilation, collection and upload remain gated until all parity
and device checks are complete and both repository variables `NEXADEV_PARITY_COMPLETE`
and `NEXADEV_RELEASE_READY` are explicitly set to `true`.

## Upstream and licensing

The Android app is based on easyIDE, licensed under **AGPL-3.0**. Third-party components
have separate licenses; see `THIRD-PARTY-NOTICES.md` in the build artifact. The branding
patch and build recipe are also released under AGPL-3.0.
