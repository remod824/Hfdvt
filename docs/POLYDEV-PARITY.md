# NexaDev Studio — PolyDev parity tracker

This tracker separates inherited easyIDE capabilities from NexaDev features that still
need implementation. A checkbox is not a feature claim: it is only closed after code,
automated tests, and device-level verification exist.

## Verified upstream baseline (easyIDE, pinned at 8d339ebaf3bb02ceec9516dcf440456f2977e093)

- [x] Android-native IDE shell, project browser, file tree and tabbed editor
- [x] On-device Ubuntu userland through PRoot (not a security boundary)
- [x] Terminal and process execution in the Linux environment
- [x] Git UI and local repository operations
- [x] Language-server client, diagnostics and language packs
- [x] Declarative extension packs, themes and appearance settings
- [x] Git network operations include clone, fetch, pull and push; host tokens are encrypted with Android Keystore and passed only to the git process environment. GitHub personal access tokens work as host credentials.
- [ ] GitHub OAuth/device flow, merge-conflict editor and end-to-end auth recovery remain unimplemented or unverified.
- [ ] VS Code extensions that execute code are not supported (Node extension host not built)
- [ ] Upstream includes a sample agent extension that invokes `claude -p` when installed; it is not a production-ready integrated agent and otherwise falls back to echo
- [ ] No debugger or notebook support in upstream

## NexaDev parity work

### Current implementation status (2026-11-29)
- [x] CI unit tests and extension smoke tests passed on the current implementation; Android Lint exposed one upstream Compose resource-access error, now patched in the reproducible build recipe and awaiting a clean rerun.
- [x] NexaDev app ID, display name and adaptive launcher branding are applied by the reproducible build script.
- [x] Native NexaDev AI panel is wired into the active workspace with Android Keystore-backed provider profiles, OpenAI-compatible model discovery, streaming chat, workspace-scoped file search/read, staged write approval/rejection, hash-guarded apply/undo and confirmed bounded test tasks. Provider credentials and device behavior still need real-device verification.
- [x] NexaDev Templates opt-in sample extension is packaged under `assets/extension-samples` with launchers for HTML/CSS/JS, React/Vite, Vue/Vite, Svelte/Vite, Next.js, Express, NestJS and Go. CI checks the manifest, shell syntax and isolated launcher behavior with mocked package managers; real dependency installation, build/reopen smoke tests and device verification remain open.
- [ ] No item below is considered release-complete until its stated acceptance and device tests pass.


### 1. Runtime and project creation
- [x] Upstream has Ubuntu + Node.js/npm and Ubuntu + Python/pip presets; NexaDev adds a dedicated Ubuntu + Go preset.
- [ ] First-run bootstrap progress, retry, integrity checks, recovery, upgrade controls and arm64 device verification.
- [ ] Version display, explicit upgrade controls, combined toolchain presets and device verification
- [x] Template launchers implemented for HTML/CSS/JS, React/Vite, Vue/Vite, Svelte/Vite, Next.js, Express, NestJS and Go (opt-in extension; real framework installs and device checks remain open).
- [x] API Workbench: HTTP methods, URL, multi-header/query/body, bounded responses, redacted headers, privacy-preserving history, saved request collections with JSON import/export and repeatable status/body assertions. Runtime headers/query/body are not persisted.
- [x] Initial Preview Server Manager extension: explicit start/status/stop/log commands with PID/log tracking, listening-port verification, collision detection and process-group cleanup (automated smoke tests added).
- [x] Project AI scaffold: AGENTS.md, a Claude Code Skill and a review-before-activation MCP filesystem example; this is project configuration scaffolding, not an MCP runtime.
- [x] NexaDev Skills Manager: project/user-scoped Markdown Skill create/list/validate/remove, validated ZIP import/export, explicit content snapshots and confirmed rollback; registry browsing, per-agent grants and device-level validation remain open.
- [x] Initial MCP configuration registry: project-local `.mcp.json` list/add/validate/remove, JSON-array argument validation, atomic writes, 0600 permissions and explicit removal confirmation. This manages config only; it is not an MCP client/runtime.
- [ ] Framework install/build/launch/reopen smoke tests on arm64 Android; error recovery and offline handling
- [x] Embedded localhost-only WebView preview with manual reload, external top-level navigation blocked, file/content access disabled and cleartext HTTP allowed only for localhost.
- [x] Preview manager: common local development-port discovery and automatic free-port startup, localhost readiness checks, manual stop-all for identity-verified managed servers, viewport controls and JavaScript warning/error console.
- [ ] Framework-specific hot reload controls, Android lifecycle cleanup and device tests.
- [x] Isolated smoke tests for all eight template launchers and safe AI-config scaffold creation (mocked package managers; not real dependency installs)
- [ ] Template smoke tests: real dependency install, build, launch and reopen on arm64 Android

### 2. AI coding agent
- [x] Android Keystore-backed provider vault with add/select/delete UI, OpenAI-compatible model discovery and model selection
- [x] AI chat panel wired into the active Android workspace; provider/model changes reset stale agent context
- [x] Streaming response transport with regression tests for SSE content deltas (device/provider compatibility still needs verification)
- [x] Native workspace-scoped file search/read and bounded text-file proposals; symlink/path traversal checks and size limits
- [x] Staged file-write review UI with explicit apply/reject and conflict detection
- [x] Fixed, project-detected test tasks with confirmation, bounded output and a two-minute timeout; PRoot is not a security boundary
- [x] Bounded on-demand source symbol search across common languages, using secret-aware inventory and file/result/byte limits.
- [x] Persistent per-project file inventory index and approval-first AI patch/move tools; inventory is metadata-based with bounded on-demand content/symbol search, not a fully materialized text index.
- [x] Persistent per-project AI file checkpoints: before-content snapshots and content-hash guarded undo survive app restarts.
- [x] Multi-file write proposals are staged as one review batch with independent per-file apply/reject controls (automated workspace staging test added; full Android device verification remains open)
- [x] Multi-file approval UI: batched proposals are reviewed and accepted/rejected per file before the agent resumes.
- [ ] Plan preview for destructive or network actions (the current AI toolset does not expose those actions).
- [x] Per-file accept/reject and persistent content-hash guarded undo checkpoints.
- [ ] Production unified-diff review with context and richer hunk controls; current preview is a basic bounded line diff.
- [x] Bounded conversation/tool payloads, network timeouts and streamed response text
- [x] Active AI HTTP request cancellation disconnects all tracked calls; disposing the chat panel cancels active requests (automated cancellation regression test; device verification remains open).
- [x] Provider-reported prompt/completion token usage is displayed when available.
- [x] Optional USD cost estimates from provider-reported token counts and user-entered per-million input/output rates, with validation tests.
- [ ] On-device verification of token usage and cost estimates across providers.
- [x] Bounded per-project AI conversation history persists privately without API credentials; explicit restore/clear controls and isolation/size/role tests.
- [x] Regression tests for path traversal/symlink escape, API credentials in provider errors/history, and failed approvals preserving proposals for safe retry.

### 3. Web preview and dev-server manager
- [x] Initial start/stop/status/log process manager with PID and log tracking
- [x] Startup listener verification, port-collision checks, process-group termination when setsid is available, and `/proc` start-time PID identity checks to avoid signalling a reused PID (Linux smoke-tested)
- [ ] Android app lifecycle cleanup, background recovery and device-level descendant-process tests
- [x] Local WebView preview with manual reload, mobile/desktop viewport controls and JavaScript warning/error console (device verification remains open)
- [ ] Hot reload where the selected framework supports it
- [ ] Tests for app backgrounding, process death and cleanup

### 4. API workbench
- [x] HTTP methods, URL, one optional header and text/JSON body in the initial extension
- [x] Response status, headers, elapsed time and bounded body output
- [x] Query-parameter editor, multi-header editor, formatted JSON viewer and privacy-preserving request history; sensitive headers/body are passed via temporary curl config/files, not curl argv
- [x] Saved request collections, JSON import/export and repeatable response assertions (headers/query/body supplied at runtime)
- [ ] Android Keystore-backed environment profiles with encrypted secrets, UI-managed secret references and full log redaction

### 5. Git and collaboration
- [x] Upstream Git remote clone, fetch, pull and push operations
- [x] Host token storage encrypted with Android Keystore; tokens are passed to one git process through its environment, not written to remote URLs or .git/config
- [ ] GitHub OAuth/device flow; current authentication uses a user-supplied personal access token
- [x] Backup-first Git conflict recovery: inspect unmerged paths, save base/ours/theirs blobs in private `.git` storage, restore a selected version, validate markers/whitespace and explicitly stage one resolved file.
- [ ] Native merge-conflict editor and on-device validation
- [ ] Device tests for auth expiry, rejected push, merge conflict and offline recovery

### 6. Deploy and package
- [x] Initial Vercel preview/production and Cloudflare Pages preview/production CLI commands with exact typed confirmation and workspace-bounded output directories
- [ ] Android Keystore-backed provider credentials; current CLI auth state remains in the Linux home directory
- [ ] Live deployment tests, project linking, secret handling and preview/production environment verification
- [x] Export sanitized deployment logs with bounded retention, known-token/authorization redaction and workspace-relative export.
- [x] Export static build artifacts as workspace-bounded, secret-filtered ZIPs with size/file limits and symlink/traversal/overwrite rejection (automated smoke tests).
- [ ] Android APK/AAB export guidance or build pipeline with signing kept user-controlled

### 7. Extensibility and quality
- [x] Project MCP server configuration registry with validation and explicit add/remove controls
- [x] One-shot stdio MCP transport with JSON-RPC initialization, bounded tool discovery, supported JSON Schema input validation, explicit per-tool grants and per-call confirmation; server process groups are terminated after each one-shot session (automated descendant-cleanup and schema-validation smoke tests).
- [x] Per-tool MCP allowlist grants/revocation in `.mcp.json`, plus a separate exact confirmation for every tool call.
- [ ] Persistent MCP sessions, AI-agent integration, OAuth/secret storage and device-level validation
- [x] Project-level AGENTS.md and Claude Code Skill starter with reviewable safety instructions
- [x] Initial native Skills Manager extension with project/user scope, create/list/validate/remove and semver metadata
- [x] Skill ZIP import/export with archive traversal/symlink/size checks; explicit snapshots and confirmation-gated rollback
- [ ] Skills registry browsing, per-agent scope grants and device-level validation
- [ ] Optional reviewer/test agents with bounded tool permissions
- [ ] Accessibility, localization, low-memory and small-screen regression tests
- [ ] Crash recovery, backup/restore and migration tests

## Release gates

1. CI unit tests pass on the pinned source revision.
2. Only after every parity item and device gate is verified, explicitly enable both NEXADEV_PARITY_COMPLETE and NEXADEV_RELEASE_READY; all APK build, collection and upload steps require both variables.
3. Instrumented tests pass on supported Android versions and arm64 hardware.
4. Every user-facing feature above has a reproducible acceptance test.
5. No release is described as PolyDev-complete while any required parity item remains open.

## Important limits

- This is an independent implementation using an AGPL-3.0 upstream foundation; it does
  not copy PolyDev's proprietary source, branding, or assets.
- AI provider access, cloud deployments and GitHub operations require the user's own
  accounts/keys and explicit approval.
- PRoot provides a Linux userland, not a security sandbox.
- "Zero bugs" cannot be guaranteed; regressions must be tested and fixed continuously.
