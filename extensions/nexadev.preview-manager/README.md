# NexaDev Preview Server Manager

This opt-in extension starts and tracks development-server processes in the active Linux workspace.

- Start asks for a port and a shell command; the command is executed only after the user invokes it.
- Status lists registered process IDs and local preview addresses.
- Stop sends a termination signal to the registered process.
- Logs displays the last 120 lines.
- PID and log files live under `$HOME/.nexadev/servers`, not in the project.
- Startup verifies that the requested local port accepts a TCP connection and rejects an occupied port. On systems with setsid, stop targets the managed process group; otherwise it stops the tracked process only.
- This is not yet an embedded WebView preview. App restart/background lifecycle, Android PRoot behavior and descendant-process cleanup still need device tests.
