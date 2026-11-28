# NexaDev Skills Manager

A small project/user-scoped manager for Markdown Skills. It creates, lists, validates, imports/exports, snapshots/restores and removes `SKILL.md` folders under `.claude/skills` (project) or `~/.claude/skills` (user).

Validation checks YAML front matter, folder/name agreement, a short description, semver metadata and a 64 KiB size limit. Removal requires the exact phrase `REMOVE SKILL`. The extension never executes Skill instructions or installs third-party content.

Not yet implemented: registry browsing, per-agent scope grants, and device-level validation. ZIP import rejects traversal, symlinks, oversized archives and existing-name overwrites. Snapshot/rollback is explicit and requires confirmation; no Skill content is executed. PRoot is not a security boundary.
