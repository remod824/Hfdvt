# NexaDev MCP Registry

Manages project-local stdio server entries in `.mcp.json`: list, add, validate and remove. JSON writes are atomic and use mode 0600; existing entries are never overwritten, arguments are parsed as a JSON string array, and removal requires an exact confirmation phrase.

Adding a server only writes configuration; it does not install or launch the server. Review the command, package source, arguments and permissions before enabling it in an agent. PRoot is not a security boundary.

This is not an MCP client/runtime: native MCP transport, tool discovery, per-tool approval prompts, runtime allowlists, OAuth/secret storage and device testing remain unimplemented.
