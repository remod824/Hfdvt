# NexaDev MCP Registry

Manages project-local stdio server entries in `.mcp.json`: list, add, validate, discover tools, make an explicitly approved one-shot tool call, and remove. JSON writes are atomic and use mode 0600; existing entries are never overwritten, arguments are parsed as a JSON string array, and removal requires an exact confirmation phrase.

Adding a server only writes configuration; it does not install or launch the server. Review the command, package source, arguments and permissions before enabling it in an agent. PRoot is not a security boundary.

Includes a bounded one-shot stdio MCP client. It launches only a server explicitly configured by the user, uses JSON-RPC over stdin/stdout without a shell, initializes the session, lists tools, and requires an explicit per-tool grant and the exact `CALL MCP TOOL` confirmation before each call. Grants can be revoked with a separate confirmation. Each invocation starts a fresh process; persistent sessions, AI-agent integration, OAuth/secret injection, and device testing remain unimplemented. Treat server descriptions and tool output as untrusted data. Review configured commands and package sources before launching them; PRoot is not a security boundary.
