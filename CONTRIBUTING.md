# Contributing

Thanks for helping make Papricot better.

## Ground rules

These are product requirements and are not negotiable in contributions:

- No network access, no `INTERNET` permission, no code that talks to a server.
- No analytics, telemetry, crash reporting services, ads, trackers or Google Play Services, directly or through dependencies.
- No feature gates, watermarks, limits or nag screens.
- No broad storage permissions; files are accessed through the Storage Access Framework.

See [PLAN.md](PLAN.md) for the full scope and architecture.

## Licensing and sign-off

The project is licensed under the GNU Affero General Public License v3.0 or later.
By contributing you agree that your contribution is licensed under the same terms.

Every commit must carry a Developer Certificate of Origin sign-off (`git commit -s`), confirming you have the right to submit the work under the project license (see https://developercertificate.org).

New source files start with an SPDX header:

```kotlin
// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later
```

## Before you open a pull request

- Run `scripts/doctor.sh` once to check your environment.
- Run every check locally (the command will be listed here once the build exists) and make sure it passes.
- Add tests for every change; bug fixes start with a test that reproduces the bug.
- Check UI changes in light and dark mode, right-to-left layout, large font and on a tablet.
- Never weaken lint rules, disable tests or lower thresholds to make a change pass.

## Reporting bugs

Include the app version, Android version and device, the steps to reproduce, and what you expected.
If a specific PDF triggers the bug, attach it only if it contains nothing private.
For security problems, follow [SECURITY.md](SECURITY.md) instead.
