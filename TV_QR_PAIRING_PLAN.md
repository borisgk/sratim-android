# TV QR Code Server Setup & Mobile Pairing Plan

## Goal
Eliminate D-pad remote typing when configuring remote or custom-credential Sratim servers on Android TV by hosting a lifecycle-bound, ephemeral LAN pairing server on `:app-tv` paired via QR code from either:
1. **Any phone's built-in camera & mobile browser** (zero app required; iPhone or Android), or
2. **Sratim Mobile (`:app-mobile`) "Send to TV"** (one-tap multi-server push via Google Play Services system QR scanner, requiring zero `CAMERA` manifest permission).

---

## Architecture & Security (`com.rus9n.sratim.core.pairing`)

1. **Ephemeral LAN Listener (`LanPairingServer`)**:
   - Binds `java.net.ServerSocket(0, 16, InetAddress.getByName(localLanIpv4))` strictly on the TV's private Wi-Fi/Ethernet IPv4 interface using an OS-assigned ephemeral port.
   - Generates a 128-bit CSPRNG one-time session token (`32` hex characters) and an ephemeral **RSA-2048** keypair (`e = 65537`) per QR session.
   - Session URL encoded into QR: `http://<tv-lan-ip>:<port>/pair?t=<token>` (~58 chars for low-density, couch-scannable QR codes).
   - **Lifecycle & Timeout**: Active only while `SetupMode.QR_PAIRING` is visible on screen, with a 5-minute idle expiration timer (`Refresh QR Code` action on expiry) and immediate socket teardown on `Back`, mode switch, `ViewModel.onCleared()`, or successful pairing.

2. **Ephemeral RSA-2048 Payload Encryption (`QrPairingCrypto`)**:
   - Avoids scary browser self-signed TLS warnings on raw LAN IPs while still keeping credentials encrypted over local Wi-Fi.
   - Uses chunked `RSA/ECB/PKCS1Padding` (`<= 190`-byte UTF-8 chunks -> 256-byte RSA ciphertext blocks, Base64-encoded), with the 128-bit session `token` bound inside the encrypted JSON envelope (`PairingPlaintextPayloadDto`).
   - **Browser client**: ~35 lines of inline zero-dependency JS using `window.crypto.getRandomValues` (available in non-HTTPS contexts, unlike `crypto.subtle`) + native `BigInt` modular exponentiation.
   - **Android (`:app-mobile` & `:app-tv`)**: Standard `javax.crypto.Cipher.getInstance("RSA/ECB/PKCS1Padding")`.

3. **HTTP Endpoints**:
   - `GET /pair?t=<token>`: Validates token in constant time, notifies TV UI that a phone connected, and serves a dark-themed responsive mobile web form embedding the session's RSA public modulus/exponent.
   - `GET /pair/info?t=<token>`: Returns `PairingInfoResponseDto` (`deviceName = Build.MODEL`, Base64 X.509 RSA public key, remaining TTL) for `:app-mobile`.
   - `POST /pair/submit?t=<token>`: Decrypts `PairingEncryptedRequestDto`, verifies inner `token`, synchronously validates `POST /api/v1/login` from the TV against every submitted server, and:
     - **On failure**: Keeps the QR session open and returns `{ "ok": false, "error": "..." }` so the phone browser or mobile app displays the exact error for immediate retry without re-scanning.
     - **On success**: Upserts all verified profiles in `ConfigManager`, activates the designated primary profile, returns `{ "ok": true, "savedCount": N, "activeLabel": "..." }`, closes the `ServerSocket`, and completes TV setup.

4. **Profile Upsert Semantics (`ConfigManager.upsertPairedServers`)**:
   - Matches existing TV profiles by case-insensitive `cleanHost` + trimmed `username`.
   - Matching profiles are updated in place (preserving UUID `id`, updating `serverUrl`, `password`, fresh TV `token`, and `name` when non-blank).
   - Non-matching profiles are appended with a new UUID `id`.
   - Sets the designated primary server as active on the TV.

---

## UX Flows

### Android TV (`:app-tv` — `preferQrForAdd = true`)
- **Initial Startup (`AUTO_DISCOVERY`)**:
  - Actions: `Search Local Network` (default focus), `Set Up with QR Code`, `Enter with Remote`.
  - If `Search Local Network` finds no default `localtv:localtv` server, transitions directly into `SetupMode.QR_PAIRING` with notice banner and `Enter with Remote` fallback button.
- **Adding a Server (`+ Add Server` from Home pill or Settings -> Servers)**:
  - Opens `SetupMode.QR_PAIRING` first, displaying the rendered ZXing QR card, device pairing URL, live status (`Waiting for phone…` / `Phone connected…` / `Verifying server…`), countdown/refresh, and `Enter with Remote`.
  - `Edit Server` continues opening the 3-step remote wizard directly.

### Android Mobile (`:app-mobile`)
- **Entry Points**:
  - `Send to TV` action in Settings -> Servers (`SetupScreen.kt`) and `Send to TV…` item in the Home `ServerSwitcherPill` menu (`MainScreen.kt`).
- **Flow**:
  - Launches Google Play Services `GmsBarcodeScanning` (`enableAutoZoom()`, zero `CAMERA` permission; falls back to manual pairing URL dialog if Play Services scanner is unavailable).
  - Fetches `/pair/info` from the TV and presents a confirmation sheet (`Send to <TV Model>`) with multi-select checkboxes for saved servers (all selected by default, active mobile server marked primary), pushing encrypted credentials in one tap.
