# Security policy

## Reporting a vulnerability

Please report security problems **privately**, not in a public issue:

**<https://github.com/bip-apps/BipPic/security/advisories/new>** (GitHub's "Report a vulnerability"
form; you need a GitHub account).

Please include:

- what the problem is and what an attacker could do with it;
- the BipPic version (Settings shows it) and whether it is the phone app, the TV app or the server;
- steps to reproduce it, if you can.

**Do not include personal data**: no photos, real server addresses, tokens, API keys, invite or
sign-in codes, passwords, names, emails or logs that contain them. Replace them with examples
(`https://photos.example.org`, `TOKEN`).

The bip-apps contributors are volunteers. We will read every report, answer as soon as we can, and
fix confirmed problems in a new release. Please give us reasonable time to publish a fix before you
talk about the problem publicly. We are happy to credit you in the release notes if you wish.

## Supported versions

Only the **latest release** gets security fixes (phone app, TV app and server share one version).
Please check that the problem still exists in it before reporting.

## Scope

In scope: the code in this repository (the apps and the BipPic server), including the Private
vault's encryption.

Not in scope: problems in Immich, Pocket ID or other programs BipPic works with (report those to
their projects), problems in third-party libraries that are not caused by how BipPic uses them
(see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)), and a server set up against
[server/SETUP.md](server/SETUP.md) (for example with an open port instead of a tunnel or Tailscale).

Other concerns (legal, copyright): see [LEGAL.md](LEGAL.md).
