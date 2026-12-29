# CLAUDE.md — guide for agents and developers

Entry point for anyone (human or AI) continuing work on **TunnelLock**. Read this
first, then [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) for how the code is laid
out and [`docs/DEVELOPING.md`](docs/DEVELOPING.md) for build/sign/release detail.

## What it is

A no-root Android app that forces only the apps you choose through a VPN
(V2Ray/Xray, AmneziaWG/WireGuard, OpenVPN, or SSH). It does this by creating an Android **work profile
("secure space")** where TunnelLock is the profile owner and runs an **always-on
VPN with lockdown**: if the tunnel drops, the secure-space apps keep running but
no traffic leaves. One APK has **two faces** (see `ui/MainActivity.kt`):

- **Personal profile** → `SetupScreen`: creates/opens the secure space, picks which
  apps to protect, and runs the optional device-wide fake location.
- **Secure space** (profile owner) → `MainScreen`: the real VPN client (servers,
  per-app routing, kill switch, what location the apps may see).

## Build & test

```bash
./gradlew :core:test :app:assembleRelease :probe:assembleRelease
```

Four inputs are fetched/built **outside Gradle**; exact versions + checksums are
pinned in `.github/workflows/build.yml`:

1. **Xray core** → `app/libs/libv2ray.aar` (from AndroidLibXrayLite releases).
2. **OpenVPN native binary** → `app/src/main/jniLibs/<abi>/libovpnexec.so` via
   `native/build-openvpn.sh <android-ndk-dir> app/src/main/jniLibs` (needs the NDK).
3. **AmneziaWG native binary** → `app/src/main/jniLibs/<abi>/libawgexec.so` via
   `native/build-awg.sh <android-ndk-dir> app/src/main/jniLibs` (needs the NDK and Go).
4. Then the Gradle command above.

Without these, a local `assembleRelease` will fail — CI does all of them on every
push, so the quickest "does it build" check is to push and watch **Build APK**.
`core/` has real unit tests (`:core:test`) and needs none of the above.

Requirements: JDK 17, `compileSdk 36`, Kotlin 2.2.x, AGP 8.13, Jetpack Compose /
Material 3. The Gradle wrapper (`./gradlew`) is committed.

## Layout

| Module | What lives here | Android? |
|--------|-----------------|----------|
| `core/` | Pure logic: coordinate parsing, Xray config building, update/report models. Unit-tested under `core/src/test`. | No — keep it Android-free |
| `app/`  | The app: `strict/` (secure-space / profile-owner policy), `vpn/` (tunnel, engines, mock location), `ui/` (Compose), `data/` (`AppStore`, logs, update checker). | Yes |
| `probe/`| Standalone leak-test tool installed inside the secure space. Independent of `app/`. | Yes |

Key files: `vpn/TunnelVpnService.kt` (tunnel + kill switch), `strict/Policy.kt`
(profile-owner powers: app suspend, location block, system apps),
`core/.../xray/XrayConfigBuilder.kt` (per-app exit routing),
`vpn/{XrayCore,OpenVpnEngine,SshTunnel,AwgTunnel}.kt` (engines; `native/awg` is the
AmneziaWG process, tested with `go test`),
`vpn/MockLocation*.kt` (fake location), `data/AppStore.kt` (persisted settings).

## Invariants — do not break

- **Kill switch:** when the VPN is down, secure-space apps may stay open but **no
  request may leave**. Android lockdown enforces this even if TunnelVpnService is
  killed. The e2e suite checks this directly.
- **Per-app servers:** an app with its own exit server must never use another's.
- **Signing key is pinned** (`RELEASE_CERT_SHA256`). A build signed with a
  different key cannot update an installed one — the user would have to uninstall,
  which **deletes the secure space and every app in it**. Never rotate the key.
- **Location:** never mock the `PASSIVE` provider (throws pre-12; breaks passive
  delivery device-wide on 12+). Faking is device-wide from the personal profile;
  "no location" is a profile-owner permission revoke in the secure space (for all apps
  or one), "GPS gives no answer" the user restriction `DISALLOW_SHARE_LOCATION` there.
  The two live in separate per-profile stores and do not share state.
- **Features default OFF.** New opt-in behaviour ships disabled.

## Conventions

- **Strings in both locales:** `res/values/` is Persian (the default),
  `res/values-en/` is English. Add every user-facing string to **both**.
- Format coordinates and other machine values with `Locale.US` so Persian
  digits/separators never leak into parseable text.
- **No secrets in the repo:** no credentials, tokens, passwords, **model
  identifiers, or session links** in commits, code, logs, or commit messages. CI
  reads secrets (`KEYSTORE_BASE64`, `SIGNING_PASSWORD`, optional `LOG_TOKEN`) from
  repository secrets. `AppLog` must never record secrets or one-time tokens.
- Commit trailer: `Co-Authored-By:` only. Do **not** add session/trailer links.

## Branches, CI & release

- Work on **`dev`**; the default branch is **`main`**.
- **Build APK** (`build.yml`) runs on every push; it **publishes a GitHub release
  only on `main`** and announces it via `release/notes.json`.
- **Emulator test** (`e2e.yml`) runs on pushes to the **`e2e`** branch or via
  `workflow_dispatch`; it drives `e2e/run.sh` against a booted emulator with real
  Xray, OpenVPN, SSH and AmneziaWG servers.
- **To cut a release:** on `dev`, give `release/notes.json` a **new `id`**, a
  `priority` (`optional` | `recommended` | `important` | `critical`), and `fa` +
  `en` text; then fast-forward merge `dev` → `main` and push. An unchanged `id` is
  not re-announced. `versionName = "0.1.$GITHUB_RUN_NUMBER"`.
