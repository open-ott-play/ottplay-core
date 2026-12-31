# Changelog

## [0.1.9] - Unreleased

### Changed

- ci: render the toolkit pin at fce928da (#287)
- feat: add aggregate contracts and live HLS policy (#285)

### Upgrade

TODO(release-owner)

### Security

TODO(release-owner)

## [0.1.8] - 2026-12-30

### Changed

- Add shared-core aggregate catalog model for multi-provider browsing (#281)
- chore: update ottplay-shared-core vendor package (#269)
- ci: render the toolkit pin at ff76c053 (#273)

### Upgrade

The shared-core aggregate catalog model is additive: multi-provider shelves,
cross-provider playback binding, and aggregate pagination and search ship with
JVM and JS tests; existing provider, playback, and serialized formats remain
compatible. Consumers that adopt the updated vendor package must re-qualify
the JS/JAR against their pinned manifest before merging. Keep the previous
immutable package for rollback; this release does not deploy FOSS2 or
establish physical-device acceptance.

### Security

No new external service, credential storage, or network endpoint is
introduced; the aggregate catalog reuses the existing provider adapters and
their trust policy. Vendor package delivery retains manifest and SHA-256
verification, and consumers must validate the vendor manifest before adopting
the updated JS/JAR. Existing parental-metadata validation, integrity checks,
and downgrade protections remain enabled. Package and unit checks do not
establish live device, account, or hardware acceptance.

## [0.1.7] - 2026-12-25

### Changed

- chore(deps): update github actions and reusable workflows (#248)
- ci: render the toolkit pin at e8b0536b (#250)

### Upgrade

The shared-core additions are additive: the new Plex queue, library and folder
request parsing, local-media capabilities, and player-settings patch domains
ship with JVM and JS tests, and existing APIs and serialized formats remain
compatible. The canonical app JSON contracts under `contracts/app/` are now the
source of truth; consumers (`ottplay-foss`, `ottplay-control-server` and
`ottplay-lg`) must adopt the generated copies and `contracts/app-source.json`
receipt, and qualify the candidate JS/JAR with each consumer before merging the
linked migration. The browser compatibility matrix now runs macOS targets on
`macos-15-intel`; this changes CI runner selection only, not the shipped API.
Keep the previous immutable package for rollback; this release does not deploy
FOSS2 or establish physical-device acceptance.

### Security

Browser vendor dependencies were refreshed (hls.js 1.7.5, shaka-player 5.3.9)
with pinned registry integrity, provenance manifests and distribution hashes;
the shared-core `core-js-bundle` dev dependency moved to 3.52.0. Retain the
existing integrity checks and trust policy. The canonical app contracts are
distributed with a SHA-256 receipt binding each consumer's copies to the
canonical source and generator; verify the receipt before adopting them.
Release publication retains fail-closed validation and provenance checks, and
existing parental-metadata validation and downgrade protections remain enabled.
Package and unit checks do not establish live device, account or hardware
acceptance.

## [0.1.6] - 2026-12-20

### Changed

- keep local instruction files out of git.
- add a navigation index for docs/.
- point RC fuzzing results link at canonical toolkit copy.
- Fix fuzzing scope link and mark vendored release toolkit docs.
- Reject invalid favorite scalar containers before traversal.
- Bound favorites snapshot work and retain inherited data slots.
- Bound classic group work and normalize cloud parse failures.
- Share cloud storage, scan and fingerprint contracts.
- Extract compatible classic client domain contracts.
- deliver verified browser vendor assets with dependency updates.

### Upgrade

The classic profiles are additive; existing APIs and serialized formats remain
compatible. Qualify the same candidate JS/JAR with each consumer before merging
the linked migration. These notes do not replace a published 0.1.5 artifact.

### Security

Retain the existing integrity checks and trust policy. Package and unit checks do not establish live device, account or hardware acceptance.

## [Unreleased]

### Added

- Share current storage-v2 XML framing with FOSS2 migration previews while
  preserving each legacy XML profile and the host's import security boundary.
- Add a compact source-scan status contract and one scalar UTF-16 fingerprint
  implementation; retain existing source IDs and generation ownership rules.
- Add explicit classic v1 channel-library, reference, portable-favorites,
  programme-reminder and live-stall policy contracts, with common JVM/JS tests
  and packaged JavaScript characterization checks.
- Centralize M3U user-agent presets and resolution for qualified native table
  generation, retaining custom values and host transport validation.
- Document separate producer/consumer activation gates and retain the existing
  Classic bulk paths while their JavaScript performance migration is deferred.
- Remove quadratic group projection, stored-order reconstruction, shuffle reset
  and provider-order adoption work without changing duplicate or callback order.
- Normalize malformed cloud JSON string failures to the public error contract,
  preventing parser snippets from exposing stored settings in host error text.
- Bound portable-favorites snapshot work before schema validation and preserve
  inherited array data slots without invoking accessors.

### Upgrade

The classic profiles are additive; existing APIs and serialized formats remain
compatible. Qualify the same candidate JS/JAR with each consumer before merging
the linked migration. These notes do not replace a published 0.1.5 artifact.

## [0.1.5] - Unreleased

### Changed

- Refresh the separately versioned FOSS2 consumer's shared-core source receipt
  after verifying all 125 source files; retain the existing compiled payload
  hashes and include the updated package, lockfile and Gradle wrapper inputs.
- Update the locked Gradle wrapper, shared-core browser test dependencies and
  FOSS2 player validation dependency; keep their release checks enabled.
- Harden release publication and exact-pin checkout, and use the qualified
  Ubuntu browser mirror fallback when the primary package mirror is unavailable.

### Upgrade

The shared-core API and serialized formats are unchanged. Qualify each consumer
before updating its immutable package pin and retain its previous package for
rollback. This release does not deploy FOSS2 or claim physical-device acceptance.

### Security

Pin the transitive JavaScript test runner dependencies to patched glob 14.0.2
and minimatch 11.0.1, retaining their package-lock integrity checks.

Preserve parental-metadata validation, browser qualification, retained upstream
notices and distribution hash checks. The refreshed source receipt records the
verified build inputs without substituting new unqualified compiled assets.

## [0.1.4] - 2026-10-26

### Changed

- Prepare the next shared-core candidate cycle after the published 0.1.3 release,
  keeping all owned package and Kotlin/JS workspace versions consistent.
- Refresh the pinned CI workflows and the separately versioned FOSS2 browser
  validation dependencies, including verified Shaka and core-js source provenance.

### Upgrade

Keep the prior immutable package for rollback and qualify each consumer before
changing its deployed pin. The shared-core API and serialized formats are unchanged. The official pipeline
produces JVM17 and ES5 candidate artifacts and runs the existing software checks.
This cycle does not deploy consumers or establish physical-device acceptance;
FOSS2 remains independently versioned.

### Security

Candidate artifacts retain upstream notices and exact distribution hashes.
Existing parental-metadata validation remains enabled; consumers must continue
enforcing the documented downgrade protections.

## [0.1.3] - 2026-10-18

### Changed

- Refresh the verified shared-core receipt used by the separately versioned FOSS2 consumer and declare repository code owners.

### Upgrade

The shared-core API and serialized format are unchanged. Consumer deployments remain explicit; keep the prior immutable package for rollback.

### Security

This maintenance release preserves existing parental-metadata validation and distribution checks.

## [0.1.2] - 2026-10-17

### Changed

- Support versioned parental-control metadata in the shared Kotlin core,
  including validated PBKDF2-HMAC-SHA-256 parameters while retaining legacy input
  validation. Cryptographic operations remain the consumer's responsibility.
- Require real browser qualification before distributing compiler output and
  use the qualified GitHub CLI for release publication.
- Document the original-code MIT license, retained third-party notices and the
  limits of the browser, fuzzing and device evidence.

### Upgrade

This release publishes the JVM17 and ES5 shared-core artifacts. It does not
publish or deploy the separately versioned FOSS2 application. Consumers using
schema-2 parental metadata must preserve the documented downgrade lock and
migration behavior; an older reader must not silently discard protected state.
Keep the previous immutable core package and validate consumer compatibility
before changing a deployed pin.

### Security

The shared core validates the versioned parental-control metadata and its
PBKDF2 parameters; each consumer remains responsible for performing the
cryptographic operation and preserving protected state. This package release
does not deploy FOSS2's separate PIN migration or establish target-device
acceptance. Retained third-party license notices accompany the distribution.

## Unreleased

- Update the FOSS2 test-only HTTP client and Kotlin/JS test serializer to the patched versions for GHSA-xjj6-f33q-929c and GHSA-m5mm-p8h7-m29v. Distributed player and shared-core runtime assets are unchanged.

- Enforce exact certificate-key floors for both Node relay and EPG HTTPS paths,
  including the trust-store root; RSA-2047 is rejected before any HTTP bytes.
  Require TLS 1.2+ and ephemeral elliptic-curve key agreement while preserving
  stronger operator cipher policies and fresh-session verification.

- Replace the FOSS2 parental PIN's custom repeated SHA-256 hash with native Web
  Crypto PBKDF2-HMAC-SHA-256, 600,000 iterations and a fresh 128-bit salt. Correct
  legacy PINs migrate after durable storage confirmation; failed checks do not.
  Protected operations fail closed when Web Crypto is unavailable. No CVE has
  been assigned to this project-owned weakness.
- Add versioned parental metadata to the shared Kotlin core, a downgrade lock
  for older browser clients, storage failure/read-back checks and cancellation
  of stale asynchronous PIN operations. See the FOSS2 migration guide before
  updating or rolling back; old HTTP-only TV engines may need a compatible
  HTTPS client. Target hardware performance has not been measured.
- Publish the owner-authorized MIT license for original root code, contracts and documentation; preserve existing component terms.
- Remove unused Fontello icon resources with incomplete glyph provenance and their unused CSS declaration; retain the licensed text fonts and text-based controls.

### Performance

- Reuse FOSS2 indexed catalog selections across pages and guide snapshots until
  programme boundaries. Guide updates refresh only changed channel identities;
  source, edit, favorite and guide replacements invalidate their projections.
  Add 10,000-channel regression tests and a reproducible synthetic benchmark.
  This changes FOSS2 only, not shared-core artifacts or classic deployments.

### Security

- Require OpenSSL security level 2 or an explicitly stronger configured policy
  in the FOSS2 Node relay and EPG downloader. Weak upstream certificates and CA
  chains now fail before HTTP or authentication data is sent. Keep isolated TLS
  handshakes for every request; operators must renew weak upstream certificates
  rather than disabling verification. This changes no shared-core wire schema.

- Refuse to create or change a parental PIN when secure randomness is missing,
  fails or returns invalid bytes. Existing PIN verification remains available;
  older browsers need Web Crypto before setting a new PIN. Remove the predictable
  clock/counter salt fallback and explain the requirement in the interface.
- Build FOSS2 relay transport destinations from operator-approved origins;
  only the path/query comes from the validated request. Existing exact-origin,
  redirect, DNS pinning and private-address checks remain required.
- Return a fixed error code from the loopback SWOP test server, keeping exception
  details in the local test log.
- Refresh FOSS2 `source-map-js` to 1.2.2 and pin Kotlin/JS test-tool dependencies
  `serialize-javascript` to 7.0.5 and `diff` to 8.0.3. Regenerate/install the
  checked-in npm lockfiles before testing. The core wire schema is unchanged.

### Maintenance

- Document contribution/testing rules, security boundaries and partial OpenSSF
  evidence, including the remaining license-scope and legacy parental-PIN
  cryptography questions. No certification or consumer rollout is implied.

## [0.1.1] - Development line

### Changed

- Qualify this release with a bounded RC fuzz campaign, offline target execution, and deterministic seed replay checks.
- Exercise decoded H.264 video and provider/guide journeys on all 35 extended
  browser targets. The original muxed H.264/AAC probe runs on 32; three hosted
  Windows WebKit targets use the same encoded video without AAC because the
  runner has no audio endpoint. Their reports explicitly mark AAC unverified;
  no target claims audible-output validation. Keep the separate Chromium media,
  audio-switching and legacy decoder tests.
- Serve synthetic media through loopback HTTP with byte ranges so native media
  requests can reach the same fixture outside Playwright's request routing.
- Bind release evidence to the exact source and toolkit revision, validate seed corpora, and retain engine execution counts and diagnostic artifacts.
- Document the fuzzing scope, resource limits, and the distinction between synthetic checks and target acceptance.

### Upgrade

Use the existing installation or update procedure. This release changes validation
and release tooling; existing user configuration and data formats are preserved.
Keep the previous immutable release for rollback. Test the exact RC package on the
intended target before accepting a stable promotion.

### Security

Fuzz targets and deterministic preflight commands run offline on synthetic
inputs. Setup and dependency installation may use the runner network. The
campaign rejects missing or invalid seed corpora and incomplete execution
evidence. These checks do not establish untested hardware, integrations,
credentials, or deployment behavior.

## [0.1.0]

- Publish the existing compiled JVM17 JAR, ES5 JavaScript, declarations, source
  manifest and original license notices through the shared beta/RC pipeline.
- Add bounded offline RC fuzzing of the actual Kotlin playlist parser and guide
  timeline exports, with retained corpus, mutation logs and release evidence.
- Preserve input order when programme start times compare equal, including
  negative and positive zero, so requesting one or several future programmes
  returns a consistent prefix. Add the discovered input as a regression seed
  and test the common fix on both JVM and JavaScript.
- Qualify release candidates with the existing portable, browser-consumer and
  wire checks without invoking consumer delivery.

### Upgrade

This is the first `v0.1.0-*` release line for the compiled shared-core package;
FOSS2 retains its independent `foss2-*` version and release process. No consumer
repository or running application is updated by publishing these files.
Select a candidate explicitly and keep its JVM/ES5 files, declarations,
license notices and manifest together. Review the consuming application's
compatibility checks before integrating it. For a local reproduction, use the
exact source commit and synchronize its frozen version plan as described in
`docs/CORE-RELEASING.md` in that source checkout.

### Security

The new offline RC campaigns exercise malformed playlist data and guide timing
boundaries in the actual compiled core. The equal-time ordering correction is
a consistency fix; it does not change authentication, network access or provider
URL policy. Keep the consuming application's input and access controls enabled;
this package does not perform a device deployment or establish device acceptance.
