# NexaDev Preview Server Manager

This opt-in extension starts and tracks development-server processes in the active Linux workspace.

- Start asks for a port and a shell command; the command is executed only after the user invokes it.
- Status lists registered process IDs and local preview addresses.
- Stop sends a termination signal to the registered process.
- Logs displays the last 120 lines.
- PID and log files live under `$HOME/.nexadev/servers`, not in the project.
- This is an initial process manager, not yet an embedded WebView preview. It does not guarantee that a process actually binds the requested port; it tracks the launched process. App restart/background lifecycle and descendant-process cleanup still need device tests.
