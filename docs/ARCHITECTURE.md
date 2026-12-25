# Novaro architecture

Novaro is an offline Android file-transfer app. Files move directly between
two devices on a local network; there is no server, account, ads or tracking.

## Stack and module layout

- Kotlin + Jetpack Compose (Material 3), coroutines, minSdk 26.
- **Single app module** with clean packages instead of many Gradle modules:
  - `core` — protocol, crypto, models. **Zero Android dependencies**
    (`java.net` + `javax.crypto` only), so the exact sender/receiver engines
    run in JVM loopback tests.
  - `platform` — Android integration: NSD discovery, Wi-Fi Direct, hotspot,
    MediaStore/SAF, app listing/bundling, PackageInstaller, foreground
    service, transfer session manager.
  - `data` — settings (SharedPreferences) and history (small JSON file).
    Room was deliberately not used: the data is tiny and fewer moving parts
    means fewer crash/migration paths on low-end phones.
  - `ui` — Compose screens.
- Dependencies are minimal and permissively licensed: AndroidX (Apache-2.0),
  kotlinx-coroutines (Apache-2.0), ZXing core (Apache-2.0) for QR generation
  and decoding. QR scanning uses Camera2 directly + ZXing decode, avoiding a
  heavy camera library.

## Transport comparison

| Transport | How it works | Android limits | Role in Novaro |
|---|---|---|---|
| Local Wi-Fi (LAN) + NSD | Both phones on same Wi-Fi; receiver advertises `_novaro._tcp` via NSD/mDNS, sender discovers or uses QR/manual IP+code | NSD needs multicast (lock held only while advertising/discovering). Client isolation on some routers can block peer traffic | **Primary path** |
| Local-only hotspot | Receiver starts `WifiManager.startLocalOnlyHotspot` (API 26+); QR carries SSID/password; sender joins with `WifiNetworkSpecifier` + `requestNetwork` (API 29+) and binds sockets to that `Network` | Below API 29 the sender must join manually from system Wi-Fi settings. Hotspot credentials are system-generated; reading them uses `SoftApConfiguration` (API 30+) / deprecated `WifiConfiguration` before that | Fallback when no shared Wi-Fi |
| Wi-Fi Direct | `WifiP2pManager` peer discovery/connect; receiver creates a group, sender connects to group-owner IP on the fixed Novaro port | Needs `NEARBY_WIFI_DEVICES` (API 33+) or fine location (API ≤32). Behaviour varies a lot by OEM; group-owner IP is usually 192.168.49.1 but not guaranteed | Fallback, implemented but **not hardware-verified** |
| Nearby Connections / Bluetooth | Google Play services Nearby, or Bluetooth RFCOMM | Nearby depends on Play services (not available on all devices/regions) and adds a proprietary dependency; Bluetooth is far too slow for multi-GB files | Not used |

All transports converge on the same TCP protocol, so security, resume and
integrity behaviour is identical everywhere.

## Protocol v1

Preferred port 53317 (falls back to an ephemeral port if taken; NSD and QR
always carry the real port).

### Handshake (plaintext, length-prefixed)

1. Server → client: magic `NOVARO/1`, ephemeral EC public key (secp256r1),
   16-byte salt, server `DeviceInfo` (name, SDK, ABIs, app version).
2. Client → server: magic, client EC public key, client `DeviceInfo`,
   `HMAC-SHA256(pairingKey, "client" ‖ serverPub ‖ clientPub ‖ salt)` where
   `pairingKey = SHA-256("novaro-pairing-v1:" ‖ normalizedCode)`.
3. Server verifies the MAC (constant-time), replies status + its own MAC
   (`"server" ‖ …`). A man-in-the-middle without the pairing code cannot
   forge either MAC, and a passive capture cannot decrypt the session
   (ephemeral ECDH), even if the short code were brute-forced afterwards.
4. Both sides derive `HKDF-SHA256(ECDH secret, salt, "novaro-session-v1")`
   → AES-256 session key.

The pairing code is 8 characters from an unambiguous alphabet, shown as
`XXXX-XXXX`, and embedded in the QR payload
(`novaro://connect?host=…&port=…&code=…[&ssid=…&pass=…]`).

### Encrypted framing

Every message after the handshake is one frame:
`4-byte length ‖ AES-256-GCM ciphertext`. Plaintext is `1 type byte ‖ payload`
(DataOutput encoding). GCM nonces are `direction byte ‖ 3 zero bytes ‖
8-byte counter`, so nonces never repeat within a session and frames cannot
be replayed or reordered undetected. Frame size is capped at 1 MiB; file data
uses 64 KiB chunks and is streamed end-to-end (never loaded into RAM).

### Session flow

1. **Control connection**: sender hashes every file first (streaming SHA-256),
   then sends a manifest: per file — id, sanitized name, relative path, size,
   MIME, SHA-256, kind (`FILE`/`APP_BUNDLE`), and app metadata when relevant.
2. Receiver shows the request (sender name, file list, total size, executable
   warning, compatibility warnings). **No file data flows before explicit
   acceptance.** The receiver replies per-file accept/skip plus a resume
   offset derived from an existing `.part` file.
3. **Worker connections**: up to N (setting, default 3) parallel authenticated
   connections stream files. Each worker re-handshakes with the same pairing
   code, announces `sessionId + fileId + offset`, streams chunks, and waits
   for the receiver's verified result.
4. Receiver writes to a staging `.part`, hashing the existing prefix plus new
   data. On completion it compares SHA-256 with the manifest:
   - match → atomic commit to the destination (Downloads/Novaro via
     MediaStore, a user-chosen SAF folder, or legacy Downloads on API ≤28);
   - mismatch → `.part` is kept, an error is reported, and the corrupt file
     is **never** presented as success.
5. Pause (either side), cancel, speed/ETA and per-file progress are handled
   over the control connection and local control flags. A foreground service
   (`dataSync` type) with a progress notification keeps transfers alive in
   the background; keep-screen-on and wake-lock are settings.

### Resume

`.part` files are keyed by content hash + name in app staging storage.
Re-sending the same file resumes from the partial size; a partial equal to
the full size is hash-verified and committed without re-sending data; an
oversized partial is discarded. This covers Wi-Fi drops, app restarts and
cancelled transfers.

### Received-name safety

Names and relative paths from the peer are sanitized (path traversal,
separators, control characters, length caps) before touching storage.
Manifest sizes, counts and hashes are sanity-checked. Duplicate handling
(identical-file detection by name+size+hash, plus rename/skip/overwrite
policy) runs before data flows where possible.

## Apps and games

- Listing uses `PackageManager` with `QUERY_ALL_PACKAGES` (documented
  Play-policy caveat; Novaro is distributed via GitHub/sideload). Icon, name,
  version, total size (base + splits), game category
  (`ApplicationInfo.category == CATEGORY_GAME`), search, multi-select and a
  system-app toggle are supported.
- Extraction packs base APK + **all** `splitSourceDirs` into a `.apks` zip
  with `manifest.json` (package, version, min/target SDK, ABIs present in
  splits, split names), streamed with low zip compression (APKs are already
  compressed).
- Device SDK/ABIs are exchanged in the handshake; incompatible apps produce
  warnings before sending and on the receiver's accept screen.
- Install uses the official `PackageInstaller` session API (multi-APK
  commit), always with system user confirmation. Status codes are mapped to
  understandable messages. Received APKs never auto-install.
- **Private app data cannot be transferred** — Android sandboxes it. Only APK
  files move. This is stated in the UI and README.

## Files

MediaStore browsing for images/video/audio (thumbnails via `loadThumbnail`
on API 29+), documents/downloads, recent files, SAF multi-pick and recursive
folder picking with preserved relative paths, search, select-all, share-sheet
`SEND`/`SEND_MULTIPLE` intake, received-files manager (open/share/delete,
totals, free space, incomplete parts), and full transfer history.

## Permissions (minimal, explained in UI)

- `NEARBY_WIFI_DEVICES` (API 33+, `neverForLocation`) for discovery/Direct;
  fine location only on API ≤32 where the platform requires it.
- Media read permissions per API level for browsing; SAF picking needs none.
- `CAMERA` only for QR scanning. `POST_NOTIFICATIONS` for progress.
- `QUERY_ALL_PACKAGES` for app listing; `REQUEST_INSTALL_PACKAGES` for the
  install flow (user-granted in system settings).
- Denial never crashes the app; affected features explain and offer manual
  alternatives (file picker, manual address entry).

## Known limitations

- **Not yet tested between two physical phones.** The protocol is verified by
  JVM loopback tests (real sockets, real engines); Wi-Fi Direct and hotspot
  paths are implemented per platform docs but unverified on hardware, and OEM
  quirks are expected.
- Prerelease APKs are minified release builds signed with the debug key until
  a real release key exists.
- Router client-isolation can block LAN transfers; hotspot/Direct are the
  fallbacks.
- Joining a hotspot programmatically requires API 29+; older devices join
  manually.
- Very large folders are capped at 10,000 files per session.
