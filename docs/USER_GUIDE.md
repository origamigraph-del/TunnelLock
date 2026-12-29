# TunnelLock — User guide

A step‑by‑step guide to installing and using TunnelLock. Persian: [USER_GUIDE.fa.md](USER_GUIDE.fa.md).

## 1. Install

1. On your phone, open the APK link (signed in to GitHub) and install:
   - TunnelLock: <https://github.com/origamigraph-del/TunnelLock/releases/latest/download/TunnelLock.apk>
2. **Google Play Protect** will warn that the app "could be harmful." This is expected for a sideloaded app that creates a work profile and runs a VPN — it is a heuristic warning, not a malware detection. Tap **Install anyway → Install**. (See "Permissions & Play Protect" in the README for why each permission is needed.)
3. Use the same link later to **update** — install over the top; do not uninstall.

> ⚠️ **Never uninstall TunnelLock to turn it off.** Uninstalling deletes the secure space and every app inside it. To stop protection, just disconnect.

## 2. Create the secure space

1. Open TunnelLock and tap **Create secure space**. Android sets up a Work Profile that TunnelLock owns.
2. When it finishes you'll have a second, **briefcase‑badged** TunnelLock icon — that is the app *inside* the secure space (the real VPN client). The unbadged icon is the *normal* app, used to pick apps and to set the fake location.

## 3. Add a server

Open the **briefcase‑badged** TunnelLock → **Servers**.

- **V2Ray / Xray:** copy a `vless://`, `vmess://`, `trojan://` or `ss://` link and tap **From clipboard**. Subscription links, QR codes, and a full Xray JSON config are also supported.
- **Amnezia / WireGuard:** in the AmneziaVPN app share a connection from your own server and copy the key (`vpn://…`), then tap **From clipboard**; or scan its QR codes, or open a `.conf` / `.vpn` file with **Config file**. AmneziaWG (up to 3.1), WireGuard, OpenVPN and XRay keys work. Amnezia Free and Premium keys work only in Amnezia's own app.
- **OpenVPN:** tap **Config file** and open your `.ovpn` (or paste its text). Certificates/keys must be inline; TAP mode isn't supported. If the server needs a username/password you'll be asked; it's stored only inside the secure space.
- **SSH:** tap **SSH server** and enter host, port, username, and password and/or private key — or paste an `ssh://user:pass@host:port?transport=...#name` link. Transport can be direct, TLS/SSL, WebSocket, or WebSocket+TLS (for servers behind a CDN). The server's host key is remembered on first connect (trust‑on‑first‑use).

## 4. Connect

Tap the big **Connect** button. The tunnel comes up and your protected apps go online through it. If it can't connect, the screen explains why (e.g. the server isn't answering, or the connection stalled — often the ISP filtering it).

## 5. Add apps to protect

1. Open the **normal** (unbadged) TunnelLock.
2. Tick the apps you want protected and tap **Add to the secure space**. Android asks you to confirm each install.
3. The protected copy lives inside the secure space. If an app exists both inside and outside, the normal TunnelLock warns you: the outside copy is unprotected and can be removed with one tap.

> Only the normal copy can see your installed apps (that's what `QUERY_ALL_PACKAGES` is for).

## 6. Per‑app servers (Proxifier‑style)

In the Apps section, tap an app and choose **This app's server**. Default for all apps is the main server.

- The app then reaches the internet (and its DNS) **only** through its own server. If that server is down, the app has no internet and never falls back to the main server.
- The list shows each server's protocol, address and ping, so servers with the same name can be told apart. Those without a ping are tested when the list opens; **Ping test** measures all of them again.
- Any server can be an app's own except a full JSON config: V2Ray, SSH, AmneziaWG/WireGuard or OpenVPN. This needs Android 10+.
- Each SSH, AmneziaWG or OpenVPN server chosen here is a connection of its own beside the main one, so it uses a little more battery. If it has a problem (e.g. a wrong password), the home screen says so.

## 7. Fake GPS (whole phone)

Android only lets a **normal‑profile** app be the "mock location app," so the fake location runs from the **normal** TunnelLock and changes the whole phone's location — the secure‑space apps included.

1. In the normal TunnelLock, open **Fake location (whole phone)**.
2. Set the point: type coordinates (e.g. `35.6892, 51.3890`), paste a Google Maps link, or tap **Pick on map**, move/zoom the OpenStreetMap map so the center crosshair is on the spot, and tap **Use this point**.
3. Tap **Turn on**.
4. The first time, Android asks you to pick the mock‑location app: **Developer options → Select mock location app → TunnelLock**. (Enable Developer options via Settings → About phone → tap *Build number* several times.) Make sure the phone's **Location** is on.
5. GPS, network, and fused providers are faked (not passive — it follows the others automatically), so the real position doesn't leak.

**Natural movement** (off by default) lets the fake wander a few metres with a varying accuracy, like a real receiver, instead of one fixed point. The page also warns when the phone's time zone belongs to another country than the chosen place.

**What cannot be hidden:** Android marks a fake location as "mock", and that mark cannot be removed without root. An app that looks for it will know. Give such an app no location instead:

- Secure space → **Settings → Location in the secure space**, for all apps: **The phone's location** (default), **No location** (the permission is denied) or **GPS gives no answer** (the apps keep their permission but never receive a location).
- Secure space → **Apps** → tap an app → **No location**, for that app only.
- **Check** on the same settings page compares the location the apps see, the country of the main server and the phone's time zone (not with OpenVPN). It asks Cloudflare, through the tunnel, which country the server is in.

To see what apps actually read, run TunnelProbe inside the secure space: it shows the location and whether it carries the mock mark.

## 8. Open an activation link in the secure space

When an app is both inside and outside, an email activation link opens the **normal** copy (wrong IP/location). Instead of tapping the link:

- Paste it into the normal TunnelLock's **Open a link in the secure space**, or
- Use Android's share menu → **Open in the secure space**.

TunnelLock forwards it so the *protected* copy opens it. On phones where Android's cross‑profile forwarder doesn't work (e.g. Samsung), it hands the link over via the clipboard automatically. The one‑time token inside the link is never written to the log.

## 9. Updates

- The secure‑space app checks for new versions every ~12 hours (Settings → Updates → *Check now*). The normal app checks each time you open it and shows a download button; installing in the normal profile updates both copies.
- Each release has a priority — **critical** (leak/security, daily reminder), **important** (needed for some servers, every 3 days), **recommended** (new feature, once), **optional** (settings only). If you're several versions behind, the highest priority among them applies.

## 10. Leak test with TunnelProbe

Every release includes `TunnelProbe.apk` so you can verify traffic is really blocked.

1. Install TunnelProbe and add it to the secure space with the normal TunnelLock.
2. Open the secure‑space copy, connect the VPN, and tap **Start test**. Every few seconds it tries four paths: HTTPS by IP, HTTPS by DNS, ipify (IPv4/IPv6), and UDP (STUN).
3. Drop the server, switch networks, or enable airplane mode. You should see only **BLOCKED**. "LEAK" means traffic escaped with your real IP.
4. Tap **Copy report** and send it.

**Precise mode** (optional): sends a 1‑second UDP ping from inside the tunnel and logs every gap over ~2.5 s with timestamps — good for an all‑day stability test at a 30–60 s interval.

## 11. Reliability & battery

- Grant the one‑tap **battery exemption** when asked, so Android doesn't kill the tunnel.
- With the screen off, the connection is checked once a minute (and immediately when the screen turns on); this is adjustable in Settings.
- If "Work apps" gets turned off, the normal TunnelLock warns you, and the log records how long TunnelLock wasn't running.

## 12. Troubleshooting

- **Can't connect:** read the message on the main screen. For OpenVPN it distinguishes "server not answering" from "stalled mid‑connection" (usually filtering).
- **An app has no internet:** check whether it has a per‑app server that's down; unattributable connections are dropped by design.
- **Fake location not applied:** confirm TunnelLock is selected as the mock‑location app in Developer options, the phone's Location is on, and you turned it on in the *normal* app.
- **Still stuck:** send a log — Settings → Logs → Send (and a TunnelProbe report for leaks). Logs are posted on the project's public GitHub page, where anyone can read them; they hold no passwords or keys.

## 13. Uninstalling (read first)

To stop using TunnelLock, first move any apps/data you care about out of the secure space, then remove the secure space from within the app. **Uninstalling the app deletes the secure space and everything in it.**
