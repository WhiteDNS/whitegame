# Security policy

## Supported versions

Only the [latest release](https://github.com/WhiteDNS/whitegame/releases/latest)
receives fixes. Every push to `main` produces a new release, so updating is the
fix.

## Report a vulnerability

Please report privately through
[GitHub security advisories](https://github.com/WhiteDNS/whitegame/security/advisories/new).
Do not open a public issue.

Include what is affected (Android, desktop or the provisioning server), the
version, steps to reproduce and the impact you expect. You will get a reply
within a few days, and credit in the release notes if you want it.

## What WhiteGame protects

- Tunnel private keys are generated and stored on the device. The self-hosted
  and WARP enrollment flows send only public keys.
- Release APKs are signed with one key. The pipeline checks each APK's signing
  certificate against a pinned SHA-256 digest before publishing:
  `5cf0a0e8eacf63ba83a43c47c93ceedbdf93cfac5a7b3cafdfd4e4814d027d5b`.
  Verify a download with `apksigner verify --print-certs`.
- Desktop packages verify the bundled Xray archive's SHA-256 digest at build
  time.
- The relay forwards only to its one configured target and answers only clients
  that sent to it, so it cannot be used as an open proxy or reflector.
