# Local tracker dependency

This directory is the production Go source for `github.com/anacrolix/torrent` v1.2.13 from
`github.com/tsynik/torrent`. The source module's content checksum recorded in the parent
`go.sum` is `h1:PyOTz6dpzsoIT0IhiEmg6H5VD+mFqF93Q2L9iFyqPtQ=`. The module declares the original
`github.com/anacrolix/torrent` import path and is selected by `upstream/go.mod`'s local `replace`.

Orbit's local changes are limited to tracker egress and TLS:

- Add `ClientConfig.TrackerDialContext` and pass it to HTTP tracker announces.
- Use that callback in the HTTP transport for every connection, including redirects.
- Use system certificate verification by default; allow an explicit TLS config on `tracker.Announce`
  for a deterministic trusted-root test.
- Pin tracker URLs to the selected validated IP for HTTP, HTTPS and UDP, filling default ports when
  the URL omitted one.
- Reject configured HTTP tracker proxies because their final destination is hidden from the dial
  callback.

The fork is checked in with the source so offline source archives retain all files required by the
replacement and do not depend on edits to the developer module cache.
