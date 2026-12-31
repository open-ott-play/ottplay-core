# FOSS2 parity with Modern and multi-provider clients

FOSS2 (`ottplay-foss2/`) is the compact, remote-first browser client tracked in
this repository. It is deliberately a single-source, dense-list interface: the
Television, Favorites, Guide, Video library, Sources, Settings and Local screens
are built in `src/view.js` and `src/app.js`, not from shelves or a hero.

This note records how FOSS2 relates to the Modern presentation contract and the
multi-provider `AggregateCatalog` shipped after PR #281, and what adoption
requires.

## Current state

- **Modern shelves and hero.** FOSS2 has no Modern shelves, provider folder
  rail or hero. `contracts/app/modern-presentation-v1.json` describes the
  `ottplay-foss` and `ottplay-lg` interfaces; FOSS2 does not render those
  roles, so there is no visual or behavioural divergence to fix in its existing
  screens.
- **Multi-provider aggregation.** FOSS2 resolves one active source at a time
  through `src/providers.js` and `src/library.js`. The shared
  `AggregateCatalog`, global search/favorites and `PlaybackRules` selection
  added in PR #281 are not wired into FOSS2: its committed
  `vendor/ottplay-core.js` snapshot (`0.0.0-state`) predates that export and
  contains no `AggregateCatalog`.
- **Vendored receipt.** `ottplay-foss2/scripts/check-core.cjs` verifies the
  committed `vendor/ottplay-core.js` and license bytes against
  `vendor/ottplay-core.manifest.json`, and checks that guide, archive,
  playlist, Xtream, Stalker, playback and state rules delegate to the shared
  core. The committed snapshot is intentionally refreshed by the release
  flow, not edited by hand.
- **CI candidate check.** The `browser-client` job stages the freshly built
  core into a disposable FOSS2 checkout with
  `node ../shared-core/scripts/distribute.cjs install-web "$PWD"`, runs
  `check-web`, then runs the FOSS2 test suite against that candidate. This
  proves FOSS2 still works with the new core while its committed vendor copy
  remains pinned.
- **App contracts.** FOSS2 is not a target of
  `scripts/generate-app-contracts.py`: it lives in this repository and
  receives core artifacts through `distribute.cjs`, not through a separate
  consumer checkout with a `contracts/` copy.

## Adoption path

FOSS2 can stay on its compact layout; parity does not require replacing it with
shelves. If FOSS2 later adopts the aggregate catalog or global search:

1. Refresh `ottplay-foss2/vendor/` from a compiled core with
   `node shared-core/scripts/distribute.cjs install-web ottplay-foss2` and
   commit the resulting receipt.
2. Extend `ottplay-foss2/scripts/check-core.cjs` with the aggregate/favorites
   ABI assertions it relies on, so a stale vendor snapshot fails its own
   checks.
3. Add the FOSS2 UI changes and tests in `ottplay-foss2/`; the shared domain
   rules stay in `shared-core/src/commonMain/kotlin/play/ott/core/` and the
   contract files under `contracts/app/`.

No FOSS2 source or vendor file is changed by the current core work.

## Verification

Run inside `ottplay-foss2` with the committed snapshot:

```sh
npm test
```

To verify the candidate core the way CI does, build the core and stage it into
a disposable copy of `ottplay-foss2`:

```sh
(cd shared-core && npm run pack:core)
node shared-core/scripts/distribute.cjs install-web /path/to/foss2-copy
node shared-core/scripts/distribute.cjs check-web /path/to/foss2-copy
(cd /path/to/foss2-copy && npm test)
```

The `browser-client` workflow runs the same staging and test sequence on pull
requests.
