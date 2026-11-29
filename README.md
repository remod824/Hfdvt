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
  formatted JSON responses, privacy-preserving history, saved request collections,
  JSON import/export and repeatable status/body assertions. Runtime credentials and payloads
  are supplied only when a request runs and are not stored in collections.
- Preview process manager with listener verification, port-collision checks, process-group
  cleanup and PID-reuse protection, plus an embedded localhost-only WebView preview with
  manual reload and external top-level navigation blocked.
- Vercel and Cloudflare Pages deployment commands with exact typed confirmation and
  workspace-bounded output directories.
- NexaDev Skills Manager for project/user-scoped Markdown Skills, validated ZIP import/export, version snapshots and confirmation-gated rollback.
- Initial MCP configuration registry for project-local `.mcp.json` entries. It writes
  configuration only; it is not an MCP client/runtime.
- Native NexaDev AI panel integrated into the active workspace, with Android Keystore-backed
  provider keys, OpenAI-compatible model discovery, streaming chat, workspace-scoped file
  search/read, staged file proposals with explicit approval/rejection, guarded undo and
  confirmed bounded test tasks. A compatible provider and API key are still required.

## Remaining work

- First-run runtime progress, integrity checks, recovery/upgrade controls and arm64 device verification.
- AI agent still needs a production unified-diff/hunk review, cost estimates and on-device
  provider/credential verification. Project inventory, staged multi-file proposals,
  persistent checkpoints, cancellation and conversation history are implemented.
- Embedded WebView preview now pauses/resumes with Android lifecycle and switches to a
  desktop browser User-Agent as well as a wide viewport; framework HMR behavior and
  background/process-death behavior still require arm64 device validation.
- API encrypted environment profiles and UI-managed secret references.
- GitHub OAuth/device flow, native merge-conflict editor and credential-recovery device tests.
- Persistent MCP sessions, AI-agent integration, OAuth/secret storage and device validation.
- Skills registry browsing, per-agent scope grants and device-level validation.
- Runtime bootstrap progress/recovery/upgrade UI, combined presets and real framework
  install/build/launch/reopen tests on arm64 Android.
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
