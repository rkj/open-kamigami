# Google Play publishing

The manual `Play internal release` workflow sends an already signed bundle to
the internal testing track. It cannot publish to production. Pushes and pull
requests never start it.

- `verify` (default) checks Play access and discards its edit.
- `validate-bundle` checks and uploads the bundle, then discards the edit.
- `publish-internal` runs the same checks and commits one internal release.

The bundle operations need `release_tag`, a GitHub release that contains
`open-kamigami.aab`, and `bundle_sha256` from the trusted local build.

GitHub signs in to Google with short-lived OIDC credentials. There is no stored
Google key, and the upload signing key never goes to GitHub. The `play-internal`
environment allows only `main` and holds two secrets:
`PLAY_WORKLOAD_IDENTITY_PROVIDER` and `PLAY_SERVICE_ACCOUNT`.

If a run is canceled or fails after its commit, inspect the internal track before
trying again.
