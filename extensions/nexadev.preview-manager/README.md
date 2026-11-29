# NexaDev Preview Server Manager

An opt-in local process manager for development servers launched by an explicit user command.

- Start on a selected port or automatically choose the first free common development port; discover candidate ports, inspect status, stop one server or stop all verified managed preview processes after an explicit confirmation, and read logs.
- Refuses privileged/out-of-range ports and detects an already-listening port.
- Reports ready only after the requested localhost port accepts a connection; auto-start uses the same readiness and process-identity checks.
- Uses a dedicated process group when `setsid` is available and stores a `/proc` start-time fingerprint so a stale/reused PID is never signalled as though it were the managed server.
- Tracks PID, process-group mode, start fingerprint and logs under `~/.nexadev/servers`.
- Linux smoke tests verify readiness, port collision, process identity metadata and stop behavior.
- Still missing: automatic Android lifecycle integration, embedded WebView lifecycle recovery, framework-specific hot reload controls, recovery after Android process death, and real-device descendant-process testing.
- PRoot is not a security boundary; only start commands you trust.
