# NexaDev Studio

An independently branded Android development environment built from the open-source
[easyIDE](https://github.com/ravibh5522/easyIDE) project.

## Why this foundation

The previous NexaDev prototype was a small WebView shell. It did not contain a real
Linux environment or a complete native editor. easyIDE is a much stronger starting
point: on-device Ubuntu via PRoot, a PTY terminal, project/file explorer, tabbed editor,
syntax highlighting, language servers, Git UI, themes and extension packs.

## PolyDev parity roadmap

This is a staged engineering project, not a claim that every PolyDev feature already exists.

- [x] Dedicated NexaDev build repository and reproducible upstream checkout
- [x] NexaDev package ID, app label and original launcher icon in the build patch
- [x] CI unit-test and APK-build workflow
- [x] Linux runtime presets for Ubuntu + Node.js/npm and Python/pip, plus NexaDev Ubuntu + Go
- [ ] First boot: progress, retry, integrity checks, recovery and device verification
- [ ] AI coding agent: project indexing, plan approval, multi-file tools, diff review,
      command execution, log-driven repair and undo/history
- [x] Initial local dev-server process manager and API request workbench (opt-in extensions; limited first version)
- [ ] Embedded WebView preview, process lifecycle recovery, API collections and encrypted environment profiles
- [x] Git remote clone/fetch/pull/push and Android Keystore-backed host-token storage (GitHub PAT supported)
- [ ] GitHub OAuth flow, merge-conflict editor and device-tested credential recovery
- [x] Initial project templates for HTML, React, Vue, Svelte, Next.js, Express, NestJS and Go (limited first version)
- [x] Initial API request tool and local preview process manager (limited first version)
- [x] Project-level AI instructions, a Claude Code Skill and a review-before-activation MCP example
- [ ] Full API collections, encrypted environment profiles and built-in MCP runtime
- [x] Initial Vercel / Cloudflare Pages CLI deployment commands with exact user confirmation (encrypted auth and live deployment tests remain open)
- [ ] MCP servers, project skills and delegated review/test agents
- [ ] Device testing, regression suite, accessibility and performance checks

A feature is not marked complete until it is implemented and tested. No zero-bug claim is made.

## Build and verification

GitHub Actions checks out the pinned upstream branch, applies the NexaDev branding patch,
runs repository and extension checks, Android unit tests and Android lint. APK compilation
is deliberately gated and will remain skipped until the parity checklist and device tests
are complete and the repository variable NEXADEV_RELEASE_READY is explicitly set to true.

## Upstream and licensing

The Android app is based on easyIDE, licensed under **AGPL-3.0**. Its third-party
components have separate licenses; see `THIRD-PARTY-NOTICES.md` in the build artifact.
The branding patch and this build recipe are also released under AGPL-3.0.
The upstream source and its history remain at https://github.com/ravibh5522/easyIDE.
