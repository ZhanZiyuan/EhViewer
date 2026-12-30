# Security policy for ZhanZiyuan/EhViewer

## Report a vulnerability privately

Use [Report a vulnerability](https://github.com/ZhanZiyuan/EhViewer/security/advisories/new) in this fork's **Security** tab. Sign in to GitHub and follow the [private reporting guide](https://docs.github.com/en/code-security/how-tos/report-and-fix-vulnerabilities/report-privately). If the form is unavailable, ask only for a private security contact in [Discussions](https://github.com/ZhanZiyuan/EhViewer/discussions).

Keep vulnerability details out of public issues, discussions, commits, pull requests and CI logs. Never send passwords, cookies, tokens, real browsing history, raw logs, signing keys, keystores or credentials, even in a private report.

## Scope and versions

This policy covers the Android app, native components and build and distribution processes in **this fork**. Report issues in other forks, upstream projects or gallery services to their respective owners. If a third-party component affects this client, describe the impact here privately.

Use the [latest stable release](https://github.com/ZhanZiyuan/EhViewer/releases/latest) as the reference for users. For a regression in a [CI snapshot](https://github.com/ZhanZiyuan/EhViewer/actions/workflows/ci.yml), identify the exact commit and whether the stable release is affected. Snapshots are development builds. Include older affected versions if known. There is no commitment to backport fixes to every historical release.

The following areas deserve particular attention.

- WebView and HTTP cookie sharing, login or logout failures that expose a session, and unintended account access.
- Download destinations, archive extraction, image decoding and unsafe memory or buffer handling across Rust and JNI.
- Exposure of Room records, DataStore preferences, backups or imported and exported data.
- Compromised dependencies, build automation, signing material or release integrity.

## What to include

1. Identify the build source, version name and code, commit if known, Android version, device and relevant ABI.
2. Describe the affected component, prerequisites, impact and what a user would need to do. Separate observations from possible consequences.
3. Provide the smallest safe reproduction using a test account, synthetic records or a harmless sample. Include only redacted evidence. Do not test against someone else's account or data.
4. Say what may be shared publicly and how you would like to be credited, if at all.

Use the private report for follow-up and coordinate a fix and disclosure before publishing details. For ordinary bugs, see [Contributing](CONTRIBUTING.md). For harassment or other conduct concerns, follow the [code of conduct](CODE_OF_CONDUCT.md).
