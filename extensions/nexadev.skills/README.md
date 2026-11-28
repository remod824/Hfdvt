# NexaDev Skills Manager

A small project/user-scoped manager for Markdown Skills. It creates, lists, validates and removes `SKILL.md` folders under `.claude/skills` (project) or `~/.claude/skills` (user).

Validation checks YAML front matter, folder/name agreement, a short description, semver metadata and a 64 KiB size limit. Removal requires the exact phrase `REMOVE SKILL`. The extension never executes Skill instructions or installs third-party content.

Not yet implemented: registry browsing, import/export, version history/rollback, per-agent scope grants, and device-level validation. PRoot is not a security boundary.
