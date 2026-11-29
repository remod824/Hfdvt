# NexaDev Git Conflict Recovery

Backup-first recovery tools for Git merge conflicts. The extension can list and inspect unmerged paths, save the index's base/ours/theirs blobs under the repository's private `.git/nexadev-conflict-backups` directory, restore one saved version, check a manually resolved working file, and stage only that single file after an explicit confirmation.

The helper never runs a shell, commits, pushes, or chooses a merge result automatically. Backups are mode 0600 under mode 0700 directories; symlink targets and non-regular conflict stages are rejected. Use the normal editor to resolve the file, then run Check and Stage. Restoring a saved side replaces the working file and therefore requires a separate typed confirmation.

This does not replace Git's merge UI or support binary/submodule conflicts. Review diffs before staging; no operation commits or pushes changes.
