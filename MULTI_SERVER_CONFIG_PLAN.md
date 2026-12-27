# Multi-Server Configuration Plan

## Goals & Design Decisions
1. **Multiple Saved Server Profiles**: Store multiple server configurations (including multiple accounts on the same server URL) and allow instant switching to an active server.
2. **Optional Custom Display Name**: Each profile supports an optional user-provided display name; if left blank, it falls back automatically (`hostname` when unique across saved profiles, or `username@hostname` when multiple profiles share the same host).
3. **Strict Per-Server Isolation**: Inactive servers are **never** contacted. Switching servers immediately activates the target profile's stored session token (using the existing `302`/`401` auto-login recovery flow if expired, or displaying an error/retry state if unreachable).
4. **Always-Visible Home Server Pill**: Both Mobile and Android TV Home headers always display the active server pill (even with 1 configured server) for quick 1-tap/click switching, adding a new server, or jumping to server management.
5. **Full Management in Settings**: Settings displays all saved servers with active indicator, Switch, Edit, Delete, and "+ Add Server". Deleting the active server automatically promotes the next remaining saved server; deleting the last server clears caches/TV launcher programs and returns to Initial Setup.
6. **Android TV Launcher Isolation**: The Google TV Home channel ("Continue Watching") and system "Watch Next" row reflect **only** the currently active server (updated on switch, cleared when the last server is removed), and `TvImageProvider` scopes its disk cache by active server so relative image paths never collide across servers.

---

## Architecture & Implementation Steps

### 1. Core Data Layer (`:core`)
- **`Config.kt`**:
  - Add `@SerializedName` fields to `Config`: `id: String`, `name: String = ""`, `serverUrl: String = ""`, `username: String = ""`, `password: String = ""`, `token: String = ""`.
  - Add `MultiServerState(val servers: List<Config> = emptyList(), val activeServerId: String = "")` with helper methods for resolving `activeConfig` and disambiguated `displayLabel(config)` (`name` if non-blank, `host` if unique, `username@host` if shared host).
  - Add `com.rus9n.sratim.core.data.Config` to `compose_stability.conf`.
- **`ConfigManager.kt`**:
  - Persist `servers_json` (JSON array via `NetworkClient.sharedGson` with `@SerializedName` for R8 safety) and `active_server_id` in Preferences DataStore.
  - Transparently read/migrate legacy single-server keys (`server_url`, `username`, `password`, `token`) into a deterministic legacy profile if `servers_json` is not yet populated, and persist the migrated representation on first write.
  - Expose `multiServerStateFlow: Flow<MultiServerState>` and keep `configFlow: Flow<Config>` emitting the resolved active `Config` (or empty invalid `Config` when none exist) for seamless compatibility with `LibraryViewModel`, `MovieDetailViewModel`, `ShowDetailViewModel`, and `PlaybackViewModel`.
  - Provide `saveServer(config: Config, setActive: Boolean = true): Config`, `setActiveServer(serverId: String)`, `removeServer(serverId: String): Boolean` (returns `true` if any servers remain, auto-selecting the next server if the active one was removed), `updateToken(newToken: String, serverId: String? = null)`, and `clearConfig()`.
- **`SratimDataCache.kt`**:
  - Include `config.id` in `ensureSession(config)` (`"${config.id}|${config.serverUrl.trim()}|${config.username.trim()}"`) so switching between profiles (even on the same URL) atomically resets in-memory libraries, Continue Watching, details, audio tracks, and resume positions.

### 2. Core ViewModels (`:core`)
- **`MainViewModel.kt`**:
  - Expose `servers: List<Config>`, `activeServer: Config?`, and `activeServerLabel: String` in `MainUiState`.
  - Reactively observe `configManager.multiServerStateFlow` (`distinctUntilChanged` on active server identity + server list): update server switcher UI state immediately and trigger a clean reload (`SratimDataCache.ensureSession` + `fetchLibraries()`) whenever the active server changes.
  - Add `switchServer(serverId: String)` to switch active server immediately (`SratimDataCache.ensureSession`, `configManager.setActiveServer(serverId)`).
  - Scope `performAutoLogin(config)`'s `configManager.updateToken(token, config.id)` so an in-flight auto-login can never overwrite a different server's token after a rapid switch.
- **`SetupViewModel.kt`**:
  - Support two modes within Settings/Setup:
    1. **Server List Mode** (default when `isSettings = true` and `servers.isNotEmpty()`): displays saved servers with `selectServer(id)`, `startAddServer()`, `startEditServer(config)`, and `deleteServer(id)`.
    2. **Wizard Mode** (default on Initial Setup, `+ Add Server`, or `Edit` existing server; also reachable directly via `startInAddMode = true` from the Home quick-switcher's `+ Add Server`):
       - Step 0: `Server URL` + optional `Display Name`
       - Step 1: `Username`
       - Step 2: `Password`, `Verify Credentials`, and `Save` (creates new UUID when adding, preserves `id` when editing, activates saved profile).

### 3. Mobile UI (`:app-mobile`)
- **`MainScreen.kt` & `MainActivity.kt`**:
  - Add an always-visible `ServerSwitcherPill` in the `TopAppBar` displaying the active server label with a dropdown menu listing all saved servers (active checkmark), **"+ Add Server"** (navigates to `settings?add=true`), and **"Manage Servers…"** (navigates to `settings`).
- **`SetupScreen.kt`**:
  - Render `ServerListContent` when in Settings list mode (cards with active badge, server name, `username • url`, tap to switch, Edit icon, Delete icon with confirmation/auto-fallback, and primary "+ Add Server" button).
  - Update `ServerStep` in the wizard to include an optional `"Display Name (optional)"` `OutlinedTextField`.
  - Support Back navigation from Add/Edit wizard back to the Settings server list (or back to Home when launched via "+ Add Server" from Home).

### 4. Android TV UI & Home Channel (`:app-tv`)
- **`MainScreen.kt` & `MainActivity.kt`**:
  - Read full TV `MainScreen.kt` (handling both empty and non-empty `recentlyWatched` header layouts) and add a D-pad-friendly `ServerSwitcherButton` pill next to `SettingsHeaderButton` showing the active server label.
  - Clicking opens a modal D-pad-navigable server switcher dialog listing all saved servers (focus starts on active server), **"+ Add Server"**, and **"Manage Servers…"**.
  - Whenever active server changes or `recentlyWatched` updates (including empty list on a new server), publish the active server's items to `TvHomeChannelPublisher.publishRecentlyWatched` (clearing launcher programs if all servers are removed).
- **`TvHomeChannelPublisher.kt` & `TvImageProvider.kt`**:
  - Reset `lastPublishedSignature` or include `activeServerId` in the signature and `TvImageProvider.buildImageUri(serverId, relativePath)` so launcher artwork URIs and disk cache files (`sha256("$serverId|$baseUrl|$relativePath")`) are strictly isolated per server, and add `clearAllPrograms(context)` when no valid server remains.
- **`SetupScreen.kt` (TV)**:
  - Add D-pad-friendly `ServerListStep` for Settings (`Set Active`, `Edit`, `Remove`, `+ Add Server`, `Back`) and add the optional `"Display Name (optional)"` field to `ServerStep`.
