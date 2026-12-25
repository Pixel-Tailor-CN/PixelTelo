# Pixel Telo Privacy Policy

**Updated: December 25, 2026**

This policy describes the current Pixel Telo client. Contact checks, local rules, and policy gates run locally first. Real-time lookup, official offline synchronization, quality feedback, and community reports have separate purposes.

## 1. Permissions and local access

| Permission | Purpose |
| --- | --- |
| `READ_CONTACTS` | Check whether a number is a local contact and allow it first; resolve contact names for loaded call records; support Directory integration |
| `WRITE_CONTACTS` | Meet the system permission requirement for forwarding Directory queries; the app does not directly create, edit, or delete contacts |
| `READ_CALL_LOG` | Meet the Directory lookup forwarding requirement when targeting Android API 37 or later; the app does not batch-read the system call log |
| `READ_PHONE_STATE` | Observe call connection and end for optional vibration, overlay dismissal, and post-call feedback reminders. Manual diagnostics read only the active SIM count if already authorized |
| `VIBRATE` | Provide optional connection and hang-up vibration |
| `INTERNET` | Real-time lookup, offline database checks and downloads, manual diagnostic uploads, user-submitted quality feedback, community report management, and public support configuration and QR images when the support page is opened |
| `POST_NOTIFICATIONS` | Notify about offline updates and post-call quality feedback; automatic update checks require notification permission |
| `SYSTEM_ALERT_WINDOW` | Show an optional call overlay only after explicit enablement and permission; disabled by default |
| `CAMERA` | Decode a self-hosted pairing QR code locally when requested; release the camera when the scanner is paused or closed |

Contact lookups use the current number or numbers in the loaded page window. The app does not enumerate or upload the address book. Names are used for local display and a bounded memory cache, and are not stored in the app database or manual backups. Saving a contact opens a system screen at the user's request.

System screening and Directory callbacks supply numbers. Outgoing calls can also enter the existing identification flow. The app does not actively batch-read, export, or upload the system `CallLog`. The permission requirements are documented in the [Android Directory reference](https://developer.android.com/reference/android/provider/ContactsContract.Directory).

## 2. Data stored on the device

- **Processing records:** Depending on settings and results, numbers, times, result types, remarks, source labels, province/city information, query durations, and query backend. Online records may also contain official feedback credentials, expiry information, use states, and historical community snapshots.
- **User rules and labels:** Numbers, prefixes, source-label or location rules, remarks, matching and force-block options, and separate local number labels.
- **Offline databases:** Offline number identification data, the optional offline phone location database, and version metadata downloaded through the official synchronization channel. Offline lookups, local region lookups, and the interactive screening walkthrough run entirely on-device without sending numbers to a server.
- **Support and rating prompt state:** First foreground use, up to five qualifying sessions, up to three active dates, last counted and first displayed times, and dismissal state are stored only for this installation. Sessions require ten foreground seconds, at least thirty minutes apart; background calls and call contents are not counted. This state is never uploaded, backed up or transferred.
- **Preferences:** Multiple blocking, timeout, source-order, display, notification, vibration, and update-interval settings.
- **Self-hosted configuration:** Service address, TLS mode, SPKI pin, instance identity, and verification state. Tokens are encrypted using Android Keystore AES-GCM, stored separately, and excluded from system backup and device transfer.
- **Community management identity:** A randomly generated 32-byte installation identity stored in a no-backup directory. This is not an IMEI, Android ID, or hardware identifier. Possession grants management access to its reports, so it must be protected as a credential.

- **Local diagnostics**. Private storage retains up to three 1 MiB redacted event logs, five crash logs and ten upload records with the feedback code, source, dates, exception type and redacted note. A foreground crash opens a separate report screen. Background crashes are recorded locally without opening a screen. You can include or dismiss the latest pending crash on the diagnostics page. Dismissal removes the reminder and excludes that crash from the upload. System backup, device transfers and manual backups exclude diagnostics.

Temporary downloads are stored in app-private storage for verification and database replacement. Logs do not include complete phone numbers, tokens, complete self-hosted addresses, pins, or request/response bodies.

## 3. Network transmissions

### Manual diagnostic uploads

Only tapping Upload in Settings → About → Upload diagnostic logs or on the foreground crash screen sends a report to the official Pixel Telo service for troubleshooting. The destination remains the same in offline and self-hosted modes. Reports include the app version, device model, ROM build fingerprint, roles and permissions, background restrictions, recent process exit reasons, settings, database versions and counts, redacted events, a redacted log summary across the app’s processes, any selected crash trace and your optional note. The collector excludes phone numbers, contact names, local label content, self-hosted addresses and credentials, community installation identity and request or response bodies. Please keep personal information out of your note.

The server returns a feedback code and expiration date and periodically deletes reports. Clearing local data does not delete an uploaded report early.

### Real-time lookup

When permitted by contact checks, number rules, international-number gating, non-contact screening mode, and network settings, the app performs online lookup: the official service uses `POST /api/v3/query` (sending a normalized number, source list, and community screening preferences while pre-reading the local offline database in parallel as a timeout/offline fallback), and self-hosted services use `POST /api/v2/query` (sending a normalized number and source list). `GET /api/v2/sources` obtains available sources. A manual retry is a user-requested action.

The default address is `https://pixeltelo.api.mystery0.vip/`. Users may explicitly pair and enable their own HTTPS service. Self-hosted requests include that service's Bearer token. A self-hosted failure does not automatically forward the number to official real-time lookup. The selected service operator controls its own data handling; users should assess that operator before enabling it.

Requests do not include contacts, contact names, recordings, device location, or hardware identifiers. Number location information comes from the lookup service or the local offline location database, not device positioning.

### Official offline synchronization

`GET /api/v2/sync/check` (falling back to `/api/v1/sync/check` when needed) sends the current offline number database and offline location database versions and returns update information. This channel always uses official synchronization and does not read self-hosted tokens or configuration.

Automatic checks are disabled by default. When enabled, WorkManager checks at the selected interval, which defaults to 24 hours. Automatic database downloads are stored separately and disabled by default: when off, checks only notify about updates and downloads require user confirmation; only when both switches are explicitly enabled do separate WorkManager tasks automatically download and verify updates.

### Lookup quality feedback

Selecting an accurate or inaccurate result sends an existing feedback token and the feedback direction to official `POST /api/v2/query/feedback`. Self-hosted responses do not grant official feedback capability. The app does not automatically perform another lookup to obtain a token.

### Community reports and management

After confirmation, `POST /api/v3/community/reports` sends the random installation identity, vote kind (`spam` or `normal`), and an existing official feedback token. The server associates the number through that token. The `list`, `withdraw`, and `delete` operations under that endpoint send the identity and the necessary cursor or report ID.

Quality feedback and community reports are independent and do not automatically add a number to the personal blocklist or allowlist. Report history is obtained from the official service. Deleting a local call record does not delete a server report. Active reports can be withdrawn; withdrawn history can be deleted when its state allows it. Administrative invalidation is separate from withdrawal, and deleting history does not remove a server restriction against reporting that number again.

These network operations use HTTPS. Service operators receive the requests and connection metadata needed to serve them. This client policy does not promise retention periods for official or user-selected services that the client does not control.

### Voluntary support and ratings

Opening or explicitly retrying the support page requests public configuration from `https://pixel.mystery0.vip/support/config.json` and QR images under `/support/`. Requests contain no numbers, call contents, installation identity or self-hosted credentials; the website receives network connection information. Only an explicit save writes the QR image to photos through MediaStore, without storage permission or reading other photos.

After a payment app, Google Play or browser is opened, that service handles subsequent actions. Support is voluntary and provides no digital benefits. Pixel Telo does not read, verify or record payment or rating outcomes. Minimal local prompt counters are used only to decide when to show the optional card.

## 4. Backup, migration, and deletion

System backup and device transfer exclude the runtime `app-database` and encrypted self-hosted tokens. The random community identity is also excluded. Support and rating prompt counters are also excluded from cloud backup, device transfer and manual backups. Other preferences retain the existing system backup behavior.

Manual ZIP backups can include processing records, block/allow lists, and local number labels. Records may include historical community display snapshots. Backups do not include contact names, self-hosted tokens, the community identity, feedback tokens, or reporting eligibility. They contain complete numbers and user remarks; users should select trusted storage and protect their archives.

Users can disable network lookup and optional display/notification features, and delete local records, rules, labels, or the offline database. Uninstalling or clearing app data removes local data but does not automatically delete submitted server reports. Losing the old installation identity removes access to its report history. Creating a replacement identity requires confirmation and does not restore that access.

## 5. Data collection the app does not perform

The app does not read hardware identifiers, record calls, obtain device location, or upload the address book or complete system call history. It does not silently upload usage analytics or crash diagnostics. Redacted reports are sent only when you tap Upload. The random community identity and user-requested feedback/reports are the separate data processing described above.

## 6. Children, changes, and contact

The app is not directed to children under 13 and does not knowingly collect their personal information. Changes to this policy will be reflected here and in its date.

For privacy questions, use [GitHub Issues](https://github.com/Pixel-Tailor-CN/PixelTelo/issues). Do not include raw phone numbers, tokens, or installation identities in public reports.
