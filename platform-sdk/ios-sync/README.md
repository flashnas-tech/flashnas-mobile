# Embedded iOS sync boundary

These Go sources are compiled beside the pinned Tailcat `cmd/libtailcat` entrypoint
into **one** archive. They are not a standalone executable or a second Go runtime.
The product build does not download or compile this archive implicitly.

`flashnas_sync.h` is private to the native KMP adapter. Handles belong to one
account generation; only one engine can own Syncthing's process-global locations.
The caller supplies its private durable account root and retains directory access
for all configured folders. File selection and account authorization remain KMP
responsibilities. No raw control address or API key crosses this boundary.

The production iOS SyncHost and native Files picker are connected. Product
acceptance is still in progress: sandbox Files selection, LAN file exchange and
bidirectional 512 MiB transfer with process restoration have passed. One initial
Go SIGABRT remains under investigation; later successful restarts do not resolve
it. Combined Tailcat sync and external-provider coordination remain unverified. Tests are
copied beside these sources in an isolated pinned-source build.

`fn_sync_phase` exposes only a non-blocking fixed startup-stage enum. KMP records
stage changes and bounded periodic wait timing through the existing diagnostics;
no root, device identity, control address or key is returned by this call.

`fn_sync_logs` drains bounded, sanitized diagnostic counters without taking the
engine lock. The Go slog handler retains levels, pinned code locations, fixed
events and known error categories, never free text or arbitrary attributes.
KMP forwards these through existing startup, status and shutdown diagnostics.
Crash interception and unrecovered Go panic output are separate boundaries.

Explicit preparation uses `deployment/scripts/prepare_ios_mobile_native.py` and
`deployment/ios-mobile-native-lock.json`. Gradle verifies the already prepared
`mobile-native` payload; it never fetches or builds a fallback. The App's Xcode
resource phase embeds verified notices in `NativeNotices`. The iOS build applies
`syncthing-relay-url.patch` to the pinned upstream relay client. Formatting a
disconnected relay keeps the existing `<nil>` text without dereferencing an
empty URL. The lock covers the patch and the modified MPL source shipped in
`NativeNotices/THIRD_PARTY/github.com/syncthing/syncthing/lib/relay/client/`.

KMP tests cover the C ABI wrapper, shared folder configuration, native loopback
bridge, and real Tailcat transfer separately. These are not directory authorization,
full Syncthing file exchange, or product UI acceptance.
