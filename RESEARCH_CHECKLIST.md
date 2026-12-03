# Research checklist

## Hindmoviez source after the desktop app update

**Status:** Pending. The local desktop UI update does not change StreamPlay's Hindmoviez resolver, and no current `.15` runtime check has established whether this source returns links.

- [ ] Record the exact StreamPlay-for-Auras package version and hash under review. Recheck the current official StreamPlay listing/app and record its version and hash before comparison; v719 was last observed in prior research and is not a current verified listing. Then compare the embedded `invokeHindmoviez` path, including method/signature, source ID, search input (IMDb ID versus title), and relevant dynamic-domain/helper changes.
- [ ] On the updated desktop app, verify Hindmoviez is enabled, then exercise one known movie and one known episode. Record whether the normal resolver emits a Hindmoviez link, whether Orbit's title fallback runs, and any resolver/API compatibility error. Keep source attribution separate from the fact that another source may play.
- [ ] Repeat the same known-title check on Android independently. Android's generic link adapter does not use the desktop-specific Hindmoviez title retry; do not infer Android behavior from the desktop result.
- [ ] Record device/app version, plugin version/hash, title and media type, source-toggle state, outcome, and relevant redacted diagnostics. Distinguish a no-result response from a thrown compatibility error and from playback failure after a link is returned.

Do not mark this follow-up complete from plugin installation, a different StreamPlay source playing, or static method presence alone. Keep all results local unless publication is explicitly requested.
