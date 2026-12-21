# Bip Experience 2.0 — Stage 2 acceptance (phone)

Development candidate; no release or migration. Use a test family and a library with several days of photos.

- [ ] Scroll well below today's photos. Open a photo, swipe to another, return. The old scroll offset should be retained when the data/layout has not changed.
- [ ] Repeat with a filtered timeline and with Settings, Albums and Family. The timeline retains its filter and position. Changing the filter deliberately starts at the top.
- [ ] Open a search/person/place/album result, scroll, open a photo, and return. The result list restores coordinates; a fresh server response is still required. A changed list/layout can change the visible photo.
- [ ] Make an isolated test query fail (e.g. test-server disconnect); confirm explicit failure, Retry, successful recovery, and separately a genuine empty result. Cancellation must not become a failure or an empty result.
- [ ] Enter selection, change tabs and return. No stale selection or hidden bottom navigation. Verify album sharing, vault, backup and sign-out still behave as before.
- [ ] Rotate, reopen the app, switch accounts and verify that no selection, media list or credentials are restored by the new navigation state.

Run Android builds and the above device tests before release.
