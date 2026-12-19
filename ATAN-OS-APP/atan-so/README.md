# ATAN SO

ATAN SO is the standalone ordinary-user Android client. It is intentionally separate from the ATAN OS host app and ATAN King Control.

## Current scope

- User-role login only; an account whose server role is not exactly `user` is rejected.
- Encrypted local storage for the user session using Android Keystore (AES-GCM).
- User-scoped feature requests, security reports, lost-device reports, and messages through the existing ATAN Server API.
- Local user profile, connection settings, and an app information screen.
- HTTPS-only API calls pinned to the public TLS certificate exposed by the King Control read-only TLS identity provider.
- Local server URL setting; default is `https://127.0.0.1:18765`.

## Explicit exclusions

This module does not declare or use the permissions for managing the server or ATAN OS. It does not start King Control services, access the owner-session provider, create or authenticate owner accounts, start/stop QEMU, manage the kernel, or control system services.

The only cross-app permission requested is the signature-protected read-only public TLS identity permission. The TLS certificate is public identity material; no owner token is read or transferred.

## Runtime dependency

The current ATAN Server gateway is hosted locally by ATAN King Control. The gateway must already be available on the device; ATAN SO never starts it. The app fails closed if the public TLS certificate provider is unavailable or the certificate does not match the server certificate.

## Build

From `ATAN-OS-APP`:

```sh
gradle --no-daemon :atan-so:assembleDebug
```

Debug application ID: `org.atanos.so.test`

Release application ID: `org.atanos.so`

## Account and installation requirements

- ATAN SO does not create owner or administrator accounts and does not expose public self-registration. A normal user account must be provisioned by the owner through the separate owner console.
- The ATAN OS API and King Control HTTPS gateway must be running before a user signs in. ATAN SO never starts either service.
- On the same device, the Android package visibility query discovers the read-only TLS certificate provider. That provider is protected by a signature permission, so ATAN SO and ATAN King Control must be signed with the same trusted signing certificate for automatic certificate discovery.
- On a different user device, enter the server's reachable HTTPS LAN address and the SHA-256 certificate fingerprint shown in ATAN King Control. Obtain that fingerprint from the owner through a trusted out-of-band channel; the app verifies the exact certificate fingerprint and fails closed on a mismatch.
- The default loopback address is intended for ATAN SO installed on the same device as the local gateway.

## Verification

The dedicated GitHub Actions workflow runs the ATAN SO policy unit tests, Android lint, and debug APK build. On trusted pushes, if the original ATAN signing secrets are available and their certificate fingerprint matches the existing ATAN apps, it also builds a signed release APK and stores it as a private seven-day Actions artifact. It never creates a public release.
