# NexaDev Deploy

Opt-in deployment commands for an existing Vercel project or Cloudflare Pages project.

## Commands

- Vercel preview: `vercel deploy`
- Vercel production: `vercel deploy --prod`
- Cloudflare Pages preview: `wrangler pages deploy` using the supplied preview branch
- Cloudflare Pages production: `wrangler pages deploy` using the supplied production branch

Every action asks for an exact confirmation phrase before invoking a deployment CLI. The output directory must be a relative directory inside the current workspace. Cloudflare project and branch values are validated before execution.

## Authentication and limits

- Vercel and Cloudflare credentials must be provided through the host protected environment as described below; interactive CLI login is disabled.
- This extension never asks for, embeds, or writes access tokens into project files.
- Vercel must already be linked to the intended project. Cloudflare Pages project must already exist and the chosen production branch must match its configured production branch.
- Deployment output is streamed to the command UI and also saved as a bounded, mode-0600 log with known provider tokens and common authorization headers redacted. Keep the last 10 logs; list or export the latest sanitized log from the Deploy commands.
- The extension does not create projects, manage secrets, configure build settings, or verify deployed application behavior.
- Treat this as an initial CLI integration, not a fully managed deployment platform. Android Keystore-backed credential profiles and live deployment/device acceptance tests remain open.


## Authentication safety

Deploy commands require `VERCEL_TOKEN` or both `CLOUDFLARE_API_TOKEN` and `CLOUDFLARE_ACCOUNT_ID` in the host-provided protected environment. They do not invoke interactive login or rely on credentials saved by a CLI in the Linux home directory. The current mobile extension host does not yet expose an Android Keystore-backed provider-secret settings screen; until that is implemented, do not place tokens in project files, command arguments, or shell history. Live deployment remains unverified.

## Static build artifact export

- Use **Export Static Build Artifact** to package an existing workspace-relative build directory (for example, `dist`) into a ZIP in the workspace.
- The exporter refuses path traversal, symlinked paths/files, overwrites and output paths outside the workspace.
- It excludes common credential files and secret-like filenames, plus VCS and dependency directories. It enforces 25 MiB per file, 100 MiB total uncompressed data, 10,000 files and 20,000 filesystem entries.
- This is a local archive operation; it does not upload or deploy the artifact.
