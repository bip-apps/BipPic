# Changelog

All notable changes to BipPic. The apps and the server share one version (`VERSION`, MAJOR.MINOR.PATCH).

## [Unreleased]

## [0.11.0] - preview (2026-12-01)

Preview: try it, report problems; the stable version stays 0.10.0.

- **Circles: Family, Friends, Others.** "Who can see this?" when sharing. The server applies each circle's rules; a
  share can be stricter than its circle, never looser. Kids can't share outside the family ("Ask a parent").
- **Others: links that clean up after themselves.** View-only, smaller copies with no location, camera or other hidden
  details; never the originals. Expire after 1, 7 or 30 days; optional PIN and view limit; a first page with no photo
  so chat previews don't show or count anything. Needs a server reachable from the internet (your own domain).
- **Friends.** Invite a friend with a QR code; they get a simple "Shared with you" screen: albums you share with all
  friends or chosen ones, large copies with the date and town only (no exact location, faces or camera details),
  view-only unless you allow downloads, likes and short comments. Friends have no access to your library. Remove a
  friend: access ends at once.
- **Settings > Shared outside the family:** every link and Friends share, who opened it, Stop, Stop all.
- Photos only for now (videos come later); you can share your own photos.

## [0.10.0]

- First public, open-source release of BipPic (GNU AGPL-3.0-or-later): Android phone app, Fire TV /
  Android TV app and home server. The apps ask for your own server's address on first launch.
