# Changelog

## 0.1.1-test (prerelease)

- Redesigned UI to a plain Material 3 look: light theme by default following
  the system dark setting, one ordinary green primary, standard top app bar,
  side-by-side Send/Receive actions and simple menu rows. New plain
  up/down-arrows app icon. No more dark neon theme.
- Debug fixes from a crash-path audit: malformed QR codes no longer crash
  the scanner; QR camera lifecycle hardened (no open-after-close, session/
  surface released, decode throttled); wrong pairing code no longer kills
  listening; Wi-Fi Direct now actually receives peer/connection updates;
  hotspot and Direct group stop when receiving ends; foreground service no
  longer resurrects after process death; notification permission is
  requested; API 26-28 storage permission requested before receiving;
  transfer file list is lazy (folder sends); thumbnails cached and smaller;
  app-bundle extraction capped against zip bombs; cache copies cleaned up;
  same-name files from different folders no longer collide in staging;
  history writes properly locked; current screen survives process death.
- Still a debug-signed prerelease; not yet tested between two real phones,
  Wi-Fi Direct/hotspot not hardware-verified.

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
