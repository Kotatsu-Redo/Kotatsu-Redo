# Kotatsu-Redo link worker

A Cloudflare Worker with no UI. It exists so a shared manga link is a normal https url that chat apps
will linkify, and that Android will open straight in the app.

* `/.well-known/assetlinks.json` — lets Android verify this domain as an App Link for the app. Once
  verified, tapping a link opens the app directly and the request never reaches this worker.
* `/manga?source=…&name=…&url=…` — `302` to the same query on the `kotatsu://` scheme, for everyone
  the verified path doesn't cover: other browsers, desktop, a build signed with a different key.
* anything else — `302` to the GitHub repo.

No data is stored or forwarded. The link itself carries everything needed to find the manga, and the
receiving app resolves it against its own parser for that source.

## Deploy

```sh
npm install
npx wrangler login     # interactive, once
npm run deploy
```

That publishes to `https://kotatsuredo.app`, plus a
`https://kotatsu-redo-links.<your-subdomain>.workers.dev` url that is useful for testing without
depending on DNS.

`kotatsuredo.app` has to be a zone on the same Cloudflare account for the `routes` entry to bind.

## Changing the domain

The hostname lives in two places and they must match exactly:

* `routes` in `wrangler.toml`
* `appLinkHost` in `app/build.gradle`

If they differ, Android will not verify the app link and shared links quietly fall back to the
redirect instead of opening the app directly.

## Signing certificates

`ASSET_LINKS` in `src/index.js` holds the SHA-256 fingerprint of each build's signing certificate.
Verification fails *silently* if these drift from the keys the app is actually signed with. To re-read
them from a built APK:

```sh
apksigner verify --print-certs app/release/app-release.apk
```

and reformat the digest as colon-separated uppercase pairs.

## Checking verification on a device

```sh
adb shell pm verify-app-links --re-verify io.github.kotatsuredo.kotatsu
adb shell pm get-app-links io.github.kotatsuredo.kotatsu
```

The host should end up in the `verified` state. Note Android only runs verification on install, so a
domain change needs a reinstall (or the `--re-verify` above).
