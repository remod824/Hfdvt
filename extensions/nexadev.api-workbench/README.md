# NexaDev API Workbench

An opt-in HTTP client that runs inside the active project environment.

- Supports GET, POST, PUT, PATCH, DELETE and HEAD.
- Accepts an HTTP(S) URL, multiple request headers (one per line), query parameters (one `name=value` per line), and an optional text/JSON body.
- Validates method, URL, header names and query parameter names; rejects control-character/header-injection attempts.
- Saved-collection execution passes runtime headers, query values and bodies to its child through mode-0600 files in a mode-0700 temporary directory, never child argv; curl receives them through a private config/body file. Temporary files are removed on exit. The initial direct-send UI action still uses the extension host's input interpolation and needs a host-supported stdin/secret-input API to eliminate argv exposure there.
- Shows HTTP status, elapsed time, response headers and up to 200 KB of the response body; valid JSON is pretty-printed when Python is available.
- Set-Cookie response values are redacted. Request headers, query values and bodies are never written to history.
- Local history stores only timestamp, method, query-free URL, status and elapsed time under `~/.nexadev/api-history.tsv`; commands are available to show and clear it.
- Request history is local to the Linux environment, not encrypted or synced. Do not treat PRoot as a security boundary.
- Requires curl with `--url-query` support (Ubuntu 24.04 provides it) and outbound network access.
- Saved request collections support JSON import/export and repeatable status/body assertions. Headers, query values and request bodies are entered at run time and are never saved in collection files.
- Collection import rejects duplicate names, unsupported formats and oversized files, stages every new file before committing, and rolls back if any file cannot be installed; stored definitions use mode 0600 in a mode-0700 directory. Collections are local to the Linux home directory, not encrypted or synced.
- Not implemented yet: encrypted environment profiles and real-device validation.
