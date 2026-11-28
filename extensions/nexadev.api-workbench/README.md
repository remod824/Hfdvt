# NexaDev API Workbench

An opt-in HTTP request tool that runs inside the active project environment.

- Supports GET, POST, PUT, PATCH, DELETE and HEAD.
- Accepts an HTTP(S) URL, multiple request headers (one per line) and an optional text/JSON body.
- Validates header names and rejects control-character/header-injection attempts.
- Shows HTTP status, elapsed time, response headers and up to 200 KB of the response body; JSON is pretty-printed when valid and Python is available.
- Set-Cookie response values are redacted. Request headers and response bodies are temporary and are not saved by this script.
- Do not paste credentials into shared logs or screenshots. Encrypted environment profiles, saved collections, import/export and repeatable test suites are not implemented yet.
- Requires curl and outbound network access in the Linux environment.
