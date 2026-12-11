# Security policy

Papricot parses untrusted documents with native code, so security reports are taken seriously and handled first.

## Reporting a vulnerability

Please do not open a public issue for a security problem.
Once the repository is published, use its private vulnerability reporting feature ("Report a vulnerability" on the Security tab).
Include the app version, Android version and device, and, if possible, a PDF that triggers the problem.
Only share sample files you are allowed to share, and never real personal documents.

You should get an acknowledgement within 7 days.
Fixes for confirmed vulnerabilities ship as soon as they are ready, and the reporter is credited unless they prefer otherwise.

## Supported versions

Only the latest released version receives security fixes.

## Design notes

- The app has no `INTERNET` permission, so a compromised parser cannot send data off the device directly.
- The PDF engine runs in an Android isolated process with no permissions and no file system access beyond the files passed to it.
- Bundled native libraries (MuPDF and its dependencies) are updated promptly when upstream publishes security fixes.
