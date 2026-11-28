# NexaDev Studio

NexaDev Studio is a separately branded Android IDE build based on the open-source [CodeAssist](https://github.com/tyron12233/CodeAssist) project.

This repository is dedicated to NexaDev Studio build scripts and branding. The previous NexaDev WebView prototype is not part of this repository.

## Included by the upstream IDE
- Kotlin and Java editor with completion, diagnostics and navigation.
- Android XML editing and Compose/XML previews.
- On-device Android project builds and APK signing.
- Multi-module project import, Maven dependencies and Git operations.
- Optional AI coding agent using a provider API key supplied by the user.

This is an **Android application IDE**, not a 1:1 Polydev website builder. Website preview, Node.js/npm execution and hosted deployment are separate features and are not claimed to exist in this upstream base.

## Build
Open **Actions → Build NexaDev APK → Run workflow**. The workflow builds a debug APK and publishes it as the `nexadev-studio-debug` artifact.

## Upstream and licensing
- Upstream: https://github.com/tyron12233/CodeAssist
- Upstream license: GPL-3.0-or-later (see upstream `LICENSE` and `LICENSE-EXCEPTION`).
- This is an independent modified build. It uses its own app name, icon and application ID.
- The upstream project name and trademarks remain with their owners. Required license and copyright notices must be retained in redistributed builds.
- The branding patch and build recipe in this repository are provided under GPL-3.0-or-later.

See https://github.com/tyron12233/CodeAssist/blob/main/TRADEMARKS.md.
