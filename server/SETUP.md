# Your own BipPic photo server — step by step

BipPic keeps your family's photos and videos **at home**, on your own computer, instead of Google or Apple's cloud.
It is built on **Immich** (a well-known open-source photo library) and adds the family features:

- the BipPic app on every phone: automatic backup, one timeline, memories, people, places, shared albums
- **passkeys** instead of passwords (Face ID / fingerprint), and **family invites** you approve
- **BipPic on the Fire TV**: slideshows, "on this day", maps, and Bip the little robot
- an end-to-end **encrypted vault** for private photos

Plan **1–2 hours** the first time. You don't need to be an expert: copy and paste the commands. Take it step by step;
each step ends with a check.

---

## What you need

| | |
|---|---|
| A computer that stays on | Any 64-bit Linux machine (an old PC, a mini-PC; Ubuntu 22.04 or newer is the easiest). |
| Memory | **8 GB** at least (Immich recognises faces and things in photos). |
| Disk | Enough for all your photos and videos, plus 20%. A second disk for backups is strongly advised. |
| A domain name | For example `smithfamily.net` (about 10 € / $ a year at any registrar). Passkeys and invites need one. |
| A free **Cloudflare** account | It gives your server a secure HTTPS address **without opening anything on your router**. |

In this guide, replace:
- `photos.example.org` with **your** photo address (for example `photos.smithfamily.net`)
- `auth.example.org` with **your** sign-in address (for example `auth.smithfamily.net`)
- `you@example.org` with **your** email

---

## Step 1 — Install Docker

On the server, in a terminal:

```bash
curl -fsSL https://get.docker.com | sh
sudo usermod -aG docker $USER
```

Log out and back in (or restart). Check: `docker run --rm hello-world` prints "Hello from Docker!".

## Step 2 — Install Immich (the photo library)

Follow Immich's own short guide, **"Docker Compose"**, at **immich.app** (Install → Docker Compose). In short:

```bash
mkdir ~/immich && cd ~/immich
wget -O docker-compose.yml https://github.com/immich-app/immich/releases/latest/download/docker-compose.yml
wget -O .env https://github.com/immich-app/immich/releases/latest/download/example.env
nano .env          # set UPLOAD_LOCATION (where photos go) and DB_PASSWORD (any long password)
docker compose up -d
```

Check: open `http://<the server's address on your Wi-Fi>:2283` in a browser and create **your admin account**
(use `you@example.org`). Immich's network is called `immich_default`; BipPic joins it.

## Step 3 — Your secure address with Cloudflare

1. Add your domain to Cloudflare (Cloudflare shows how; it takes a few minutes to an hour).
2. In Cloudflare: **Zero Trust → Networks → Tunnels → Create a tunnel** (type *Cloudflared*), name it `home`.
3. Choose **Docker**: Cloudflare shows a command with a long secret. Run it on the server, but add
   `--network immich_default` so the tunnel can reach the photo services:

   ```bash
   docker run -d --name cloudflared --restart unless-stopped --network immich_default \
     cloudflare/cloudflared:latest tunnel --no-autoupdate run --token <THE SECRET CLOUDFLARE SHOWS>
   ```

4. Still in the tunnel, add **Public Hostnames** (you'll add the BipPic one in step 7):

   | Hostname | Service |
   |---|---|
   | `photos.example.org` | `http://immich_server:2283` |
   | `auth.example.org` | `http://pocket-id:1411` |

Check: `https://photos.example.org` shows your Immich sign-in page, with a padlock.

> Never share the tunnel secret. Nothing is opened on your router: the tunnel connects **out** to Cloudflare.

## Step 4 — Get the BipPic server

The `server/` folder of the BipPic repository is the server kit. Copy it to the server as `~/bippic-server`:

```bash
git clone https://github.com/bip-apps/BipPic.git ~/BipPic
cp -r ~/BipPic/server ~/bippic-server
cd ~/bippic-server
```

(Got a `bippic-server-kit.zip` instead? `cd ~ && unzip bippic-server-kit.zip` gives the same `~/bippic-server` folder.)

## Step 5 — Pocket ID (sign in with passkeys)

```bash
cd ~/bippic-server/pocket-id
cp .env.example .env
sed -i "s|^ENCRYPTION_KEY=.*|ENCRYPTION_KEY=$(openssl rand -base64 32)|" .env
nano .env          # APP_URL=https://auth.example.org
docker compose up -d
```

Check: open `https://auth.example.org/setup` and create **your** admin account with a passkey (your phone or
computer asks for your fingerprint / face / PIN). Use **the same email** as your Immich admin (`you@example.org`).

## Step 6 — Connect Immich to Pocket ID

1. In Pocket ID: **OIDC Clients → Add**: name `Immich`, turn **PKCE** on, and these callback URLs (one per line):

   ```
   https://photos.example.org/auth/login
   https://photos.example.org/user-settings
   app.immich:///oauth-callback
   bippic://oauth-callback
   https://photos.example.org/web/auth/callback
   ```

   (The last one is for BipPic's **web viewer**, so relatives with an iPhone or a computer can sign in with their
   passkey in the browser.)

   Copy the **Client ID** and **Client secret**.
2. In Immich (as admin): **Administration → Settings → Authentication Settings → OAuth**:

   | Setting | Value |
   |---|---|
   | Enable | on |
   | Issuer URL | `https://auth.example.org` |
   | Client ID / Client secret | from above |
   | Scope | `openid email profile` |
   | Button text | `Sign in with passkey` |
   | Auto register | **off** (new people come only through invites you approve) |

Check: sign out of Immich and sign in again with **"Sign in with passkey"**.

## Step 7 — The BipPic server

1. Two keys for BipPic:
   - Immich: your avatar → **Account Settings → API Keys → New API Key**, with the permissions
     `adminUser.create`, `adminUser.read`, `adminUser.update`, `adminUser.delete`, `user.read`,
     `person.read`, `face.read` and `asset.read` (`adminUser.update`: on a "Home Wi-Fi only" server, a new
     member chooses their password, and a kid with no email gets their phone signed in by QR code; the last
     three: the TV's People and Favorites rows). Copy it.
   - Keep Immich's **Password Login** on (Administration → Settings → Authentication Settings): BipPic's server
     uses it to sign a kid's phone in (their password is random and never shown to anyone).
   - Pocket ID: **Settings → Admin → API Keys → Add**. Copy it.
2. Settings:

   ```bash
   cd ~/bippic-server
   cp .env.example .env
   sed -i "s|^BIPPIC_ADMIN_TOKEN=.*|BIPPIC_ADMIN_TOKEN=$(openssl rand -hex 32)|" .env
   nano .env
   ```

   Fill in: the two keys, `BIPPIC_PUBLIC_URL=https://photos.example.org`,
   `BIPPIC_POCKETID_PUBLIC_URL=https://auth.example.org`, and `BIPPIC_ADMIN_EMAIL=you@example.org`.
3. Start it:

   ```bash
   mkdir -p data/app/public
   docker compose up -d --build
   curl -s http://127.0.0.1:8791/health
   ```

   Check: it answers `{"status":"ok"...}`.
4. In the Cloudflare tunnel, add one more Public Hostname **for the same name, above the Immich one**:

   | Hostname | Path | Service |
   |---|---|---|
   | `photos.example.org` | `^/(join|family|circles|friends|s|web)(/.*)?$` | `http://bippic:8790` |

Check: `https://photos.example.org/family/get` shows the BipPic download page, and `https://photos.example.org/web/`
shows the web viewer's sign-in. (Set up before this version? Add `|web` to the path and the callback URL of
step 6.)

## Step 8 — The apps

1. Put the BipPic app that your family will install at `~/bippic-server/data/app/BipPic.apk`: the invite page hands
   out this file. Use the BipPic app from the page where you got this kit (it asks for your address on first launch).
2. On **your** phone: install BipPic, open it, type `https://photos.example.org`, and sign in with your passkey.
   You're the family admin.
3. Your family: in BipPic → **Family → Invite**. Send the link (WhatsApp, SMS…); they open it, install the app and
   create their passkey; you approve them in the app. A kid with no email: choose **Kid** and **No email**, then on
   their phone BipPic → **Join with an invite** and scan the code: they're signed in (no email, no password).
   New phone later? **Manage** → **Sign in on a new phone**; a lost phone: **Sign out** next to it.
4. A Fire TV: install BipPic TV (with the **Downloader** app), open it and type `https://photos.example.org`. The TV
   shows a QR code: on your phone, BipPic → **Settings → Link a TV**, and scan it.

That's it. Photos back up from the phones automatically, and the TV shows your family's memories.

**No Android? The web viewer.** Relatives with an iPhone (or any computer) open `https://photos.example.org/web/`
in Safari and sign in with their passkey (Face ID / Touch ID); in Safari, **Share → Add to Home Screen** makes it
an app icon. It is read only: the family timeline, albums, the weekly digest, On this day, and a photo viewer
(swipe, pinch to zoom). Each person sees exactly what their own account may see (kids: the kid view; friends: only
what's shared with them). New people: the invite page has **No Android? Open the web viewer**, which joins in the
browser. Photos stream through your BipPic server: the browser never gets your Immich address or any key, only a
sign-in cookie. **Settings → Privacy check** in the app shows how many browsers are signed in, with **Sign out
all**. On a "Home Wi-Fi only" server it signs in with the password instead (Safari will warn about the home
certificate: Tailscale or your own domain is smoother).

**Sharing outside the family.** Select photos (or open an album) → **Share** → **Others**: choose how long the link
works (1, 7 or 30 days), and maybe a PIN or how many times it can be opened. Your server makes copies for it:
smaller, with no location, no camera details and no names of people; the originals never leave. Anyone with the
link sees those copies, view only, until it ends. **Settings → Shared outside the family** lists your links (how
often opened, when they end) with **Stop** and **Stop all**. Kids can't make links. It needs your own domain
(this guide's Cloudflare address): a "Home Wi-Fi only" or Tailscale-only server can't make links, and the app says
so. To turn it off: `BIPPIC_CIRCLES=0` in `.env`, then `docker compose up -d`.

**Friends.** **Family → Invite → Friend** gives a QR code; on their phone, BipPic → **Join with an invite**, and they
see **Shared with you**: only what you share with friends (**Share → Friends**, on photos or a whole album), as large
copies with the date and the town, no exact place, no camera details, no names of people. No email, no password, and
no access to your family's photos. **Family → Members → Friends** lists them, with **Remove**. Friends need to reach
your server too, so this also works best with your own domain. Keep `BIPPIC_ADMIN_TOKEN` as it is: the copies shared
with friends are sealed with a key made from it (changing it means sharing them again).

---

## Optional: BipPlay (videos) on the same machine

With BipPlay's server on this machine too, one invite can cover photos and videos (**Photos and videos** in
Invite to our family; one QR code, the BipPic invite page, offers both apps).
1. Put both containers on one Docker network (e.g. BipPic's `immich` network): in BipPlay's
   `docker-compose.yml`, add that network to its service and declare it `external: true`. Publish nothing new.
2. A shared token: `openssl rand -hex 32`. In `~/bippic-server/.env`: `BIPPIC_BIPPLAY_INVITE_TOKEN=<token>` and
   `BIPPIC_BIPPLAY_URL=http://<BipPlay's container name>:8787`. In BipPlay's `.env`:
   `BIPPLAY_INVITE_PAGE_TOKEN=<the same token>`, `BIPPLAY_INVITE_PAGE_URL=<your BipPic address, https://…>` and
   `BIPPLAY_PUBLIC_URL=<BipPlay's address as phones reach it, https://…>`.
3. Restart both (`docker compose up -d`). BipPic only ever talks to BipPlay over that private network; BipPlay
   refuses its invite calls when they come through any proxy.

## Updating

Immich: `cd ~/immich && docker compose pull && docker compose up -d` (read Immich's release notes first).
BipPic: unzip a newer kit over `~/bippic-server` (your `.env` and `data/` stay), then
`cd ~/bippic-server && docker compose up -d --build`.

## Backing up (important)

Your photos are only as safe as your backups. Back up, ideally every night and to another disk:
- Immich's `UPLOAD_LOCATION` folder and its database (see "Backup and Restore" at immich.app)
- `~/bippic-server/data/` and `~/bippic-server/pocket-id/data/` (family, TV links, the encrypted vault)

## If something doesn't work

| Problem | What to check |
|---|---|
| `https://photos.example.org` doesn't open | Cloudflare: the tunnel shows **Healthy**; the hostname points to `http://immich_server:2283`. |
| "Sign in with passkey" fails | Step 6: the four callback URLs, and the Issuer URL is exactly `https://auth.example.org`. |
| BipPic can't create a family member, or the TV has no People row | Step 7: the Immich key has all eight permissions. |
| `/family/get` shows Immich instead of BipPic | Step 7.4: the BipPic hostname with the path must be **above** the Immich one. |
| Web viewer: Pocket ID says the callback URL is invalid | Step 6: add `https://photos.example.org/web/auth/callback` to the Immich client. |
| `/web/` shows Immich | Step 7.4: the path must include `web`. |
| Logs | `docker logs bippic --tail=50`, `docker logs pocket-id --tail=50` |

## Privacy

- Photos stay on your computer. Cloudflare only carries the encrypted connection; it doesn't store your photos.
- Nothing is opened on your router. BipPic itself listens only on the machine (`127.0.0.1`).
- Links you share outside the family show only cleaned copies, kept encrypted on your server and deleted when the
  link ends. BipPic keeps no details about who opened a link (no IP address, no browser): only when.
- No ads, trackers or analytics. Nobody else (not even the person who shared this) can reach your server.
