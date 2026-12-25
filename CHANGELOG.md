# Changelog

## 0.1.0-test (prerelease)

First public test build.

- Offline transfer over local Wi-Fi with NSD discovery, QR pairing and manual
  IP/port/code entry.
- Receiver hotspot (LocalOnlyHotspot + QR credentials) and Wi-Fi Direct group
  fallbacks (implemented, not yet hardware-verified).
- Encrypted sessions: ephemeral ECDH (secp256r1) + HKDF-SHA256 + AES-256-GCM,
  pairing-code HMAC authentication, explicit receiver acceptance.
- Multi-file parallel streaming (default 3), pause/resume/cancel, resume from
  partial downloads, SHA-256 verification before commit, duplicate handling
  (rename/skip/overwrite + identical-file detection).
- Apps/games: listing with icons/version/size, base + split APK `.apks`
  bundles, compatibility warnings, PackageInstaller multi-APK install with
  user confirmation.
- Images/video/music/documents/recent browsing, SAF file and folder picking,
  share-sheet intake, received-files manager, transfer history.
- Persian (RTL) and English UI, Premium Dark + Neon Green theme.
- Foreground service with progress notification; keep-screen-on and wake-lock
  settings.
- Loopback protocol tests in CI. Minified release build, debug-signed
  prerelease; not yet tested between two real phones.
