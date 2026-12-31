# OttPlay contracts

This directory holds two canonical contract families: the service wire schema
(`ottplay-wire-v1.json`, documented below) and the app-level JSON wire
contracts in `app/`.

## App JSON wire contracts (`app/`)

`app/*.json` are the canonical sources for app-level JSON contracts that were
previously hand-copied between `ottplay-foss`, `ottplay-control-server` and
`ottplay-lg`. Unlike the wire schema there is no code generation: each
consumer receives byte-identical copies at its existing contract paths, plus
the canonical sources under `contracts/app/`, the generator and a receipt.

Canonical formatting is `json.dumps(..., indent=2, ensure_ascii=False)` with a
trailing newline. Every included contract was verified semantically identical
(`json.loads` equality) across all consumer copies before centralization, so no
semantic reconciliation was required; only whitespace/array-wrapping differed.

Included contracts and their consumer outputs (managed by the `DISTRIBUTION`
table in `scripts/generate-app-contracts.py`):

- `favorites-v1.json` → foss `contracts/`, control-server `contracts/`
- `local-media-v1.json`, `local-media-session-v1.json`, `plex-queue-v1.json` →
  foss `contracts/`, control-server `contracts/`, lg
  `rust-modules/src/app/fixtures/`
- `plex-library-v1.json`, `plex-queue-state-v2.json` → control-server
  `contracts/`, lg `rust-modules/src/app/fixtures/`
- `multiview-v1.json`, `native-provider-settings-v1.json` → control-server
  `contracts/`, lg `contracts/`
- `ottplay-embed-v1.json` → foss `contracts/` (single consumer today; kept
  canonical because it is an app-level wire contract, not server-internal)
- `aggregate-catalog-v1.json` → foss `contracts/`, control-server
  `contracts/`, lg `contracts/` (shared-core multi-provider catalogue, global
  search and provider-aware favorites contract; includes the ES5/JVM ABI shape)
- `modern-presentation-v1.json` → foss `contracts/`, control-server
  `contracts/`, lg `contracts/` (semantic Modern card, shelf, hero and folder
  roles/tokens; hosts map them to CSS, SDL or native views)

Excluded on purpose:

- All other `ottplay-control-server/contracts/*.json` files are server-internal
  specs consumed only by that repository (device registry/transport, torrent
  indexers, perf/runtime debug captures, favorites provisioning/transfer,
  global-favorites fixtures, etc.). They have no second consumer to
  deduplicate and stay maintained in place.
- `ottplay-lg/contracts/classic-screen-menu-v1.json` and
  `multiview-private-v1.json`, and the lg-only fixtures
  `plex-request-cases.json`, `native-epg-setting-v1.json` and
  `ott-settings-appearance.json`, are consumed only by ottplay-lg.
- `ottplay-foss` has no other contract files; `ottplay-wire-v1.json` remains
  governed by the wire pipeline below.
- `ottplay-swop` and `ottplay-web-vitrine` are not app-contract distribution
  targets in `TARGETS`; they consume published player and control-server
  artifacts rather than a shared-core runtime, so the new aggregate catalog and
  Modern presentation contracts are not copied into those repositories.

Run `python3 scripts/workspace-app-contracts.py` from this source checkout to
distribute, and append `--check` to verify all consumers without writing. It
uses `scripts/consumer_paths.py` sibling resolution (or the absolute
`OTTPLAY_CONSUMER_ROOT` override) and `--target foss|control|lg` to limit
scope. It requires existing checkouts with the configured origin, but permits
development branches and local changes, and refuses symlinked output paths.
`ottplay-lg` was added to `checkouts.json` for this purpose.

Each consumer contains `contracts/app/<name>.json` canonical copies,
`scripts/generate-app-contracts.py` and `contracts/app-source.json`. The
receipt binds the SHA-256 of every distributed contract plus the generator
bytes. `python3 scripts/generate-app-contracts.py --check` in any consumer
works offline with Python 3 only: it verifies the receipt against the
distributed canonical bytes, then compares every generated consumer copy.
Consumer-specific contract files (the excluded set above) are never touched.

## Service wire contracts v1

`ottplay-wire-v1.json` is the maintained service contract source. The deterministic
`../scripts/generate-wire-contracts.py` emits Go and ES5-compatible TypeScript
policy, interfaces, identifiers, limits and endpoint names. Update this source
and the generator together; never maintain policy in generated consumer files.

Run `python3 scripts/workspace-wire.py` from this source checkout to distribute,
and append `--check` to check all consumers without writing. It imports the
canonical generator's output functions, preserves the generator bytes, and uses
`scripts/consumer_paths.py` to find sibling repositories (or the absolute
`OTTPLAY_CONSUMER_ROOT` override). Use `--target main`, `swop` or `control` to
limit the workspace operation. It requires existing checkouts with the configured
origin, but permits development branches and local changes. Each shipping
consumer contains a generated copy of the schema, generator and source receipt;
`python3 scripts/generate-wire-contracts.py --check` in any consumer works offline
without this checkout. Python 3 is required; the Go target also uses `gofmt`.
Receipts bind both the schema bytes and generator bytes. The source checkout
checks receipt, generator, schema and generated implementation equality.
Do not run the canonical generator's old multi-repository entrypoint from this
source checkout: workspace path resolution belongs to `workspace-wire.py`.

Profiles deliberately retain the existing wire behavior:

- Control server: strict object decoding rejects duplicate keys and trailing JSON;
  text limits measure UTF-8 bytes after native JSON decoding, nonblank strings are
  required, command-specific fields and safe integers are checked, absolute volume
  is 0..100 and exactly one of volume/step must be present. Unknown command precedes
  unexpected-field errors, which precede invalid-value errors.
- Legacy player: known fields are optional and validated even for unrelated
  commands. Empty/unbounded strings, extra fields, finite numbers beyond the safe
  integer boundary, positive durations below 0.001 and simultaneous volume/step
  retain existing acceptance. The host dispatcher still determines support,
  channel readiness, PIN/provider policy and device effects.
- Command client: legacy delivery IDs allow 1..128 URL-safe characters, while
  the Go server emits/accepts 32 lowercase hexadecimal characters. Response batches
  allow 256 entries; acknowledgement batches allow 50.
- SWOP: client IDs allow 8..128 characters. Server text limits use UTF-16 code
  units, while player input is sent unchanged. Existing malformed JSON fallback,
  JSON-null errors, header priority, TTL rounding and burn-after-read behavior
  remain host behavior.

Go JSON, UTF-8, URL parsing, authentication, randomness and HTTP stay native.
Worker Requests/Responses, KV, crypto and HTML stay native. Browser URLs, storage,
DOM and transport execution stay in their adapters. Shared generated predicates
replace handwritten wire decisions; the generator has no player-core dependency.

Consumer fixtures exercise player command handlers, Go validators/HTTP and
Worker service scenarios. Expected data is independent of generated policy.

`ottplay-web-vitrine` is already an artifact consumer. Its verified
`ottplay-foss-dist.tar.gz` contains the player; the vitrine's own source only
stages and deploys that artifact. It contains no maintained player core or service
wire validator to migrate. Its release verification and deployment tools remain
outside this contract generator.
