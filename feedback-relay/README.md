# Plinket feedback relay

The iPhone, iPad, Mac and Android apps send voluntary reports to
`https://plinketreport.4z.nu/report`. This Node.js 24 service creates issues in
a private GitHub inbox. It runs separately from the App Store Connect webhooks
and TestFlight workers. TestFlight media stays in App Store Connect.

## Configure the private inbox

1. Restrict access to people authorized to read private reports. Keep the
   repository private and enable Issues. Create the labels `app: Plinket` and
   `feedback`. Never mirror raw feedback to a public repository.
2. In the private repository, create a mutable prerelease tagged
   `plinket-screenshots`. Leave it published as a prerelease so authorized
   readers can download the attachments. Screenshots are removable release
   assets and stay out of Git history.
3. Create a dedicated fine-grained GitHub token limited to that repository.
   Grant Issues read and write for reports and Contents read and write for
   release assets. Configure `FEEDBACK_REPOSITORY` as `owner/repository`
   and set `FEEDBACK_GITHUB_TOKEN` as a runtime secret. Never put this token
   in an app, a build argument, an image, a URL or Git.

## Run

Build the image from this directory. In Coolify, deploy one replica on the
private service network, route HTTPS to container port 8080, and use
`GET /health` for liveness. The relay checks the inbox at startup and again
before sending each report. A failed privacy or permission check prevents
delivery. Health checks do not submit reports or contact GitHub.

For local Docker Compose, copy `.env.example` to `.env`, restrict it with
`chmod 600 .env`, fill in the settings and run `docker compose up -d --build`.
The port binds to loopback. For a direct Node.js installation use
`node --env-file=.env server.mjs`, which defaults to `127.0.0.1:8080`.
Use `TRUST_PROXY=true` only behind a trusted reverse proxy that supplies
the client address as the final X-Forwarded-For entry. Otherwise disable it.

Keep the endpoint stable for installed apps. The Apple setting is
`PLINKET_FEEDBACK_URL` in `project.yml` and Android uses the same URL
in `Report.kt`. No client supplies a destination, label or GitHub credential.

## Verify and operate

Run `npm test` with Node.js 24. Tests use an in-process fake GitHub API.
For an approved live check, submit a synthetic report with a non-sensitive
JPEG. Verify the 201 receipt matches the report UUID and the issue has both
labels. Confirm the linked image requires private access and that retrying
the same report creates no duplicate.

Report text is untrusted. Keep the leading report marker in each issue for
retry detection, including after closure or a restart. Concurrent submissions
with the same ID share one operation. Screenshot uploads are verified by
size and digest before issue creation. If submission fails, a retry can reuse
confirmed assets. A failed upload or abandoned draft may leave an orphan.
Review orphaned files in the private prerelease. For a deletion request,
remove all assets prefixed by the report UUID as well as the issue.
Deleting the marker or issue allows a future retry to recreate the report.
Keep a single replica to avoid concurrent writers.

The relay keeps no report files on disk. It logs generic submission errors
without report text, screenshots, IP addresses or credentials. Rotate the
token in Coolify and restart the service before revoking the old token.
To pause intake, stop the relay service independently of the TestFlight worker.

The public endpoint accepts only JSON reports, up to 9 MiB per request,
with up to three JPEGs of 2 MiB each. It permits four concurrent submissions,
five requests per client IP and 50 globally per ten minutes. Rate counters
are in memory and reset on restart. Browser CORS is disabled.
