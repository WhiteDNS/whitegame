# WhiteGame technical documentation

[Back to WhiteGame](README.md)

## Platforms

| Platform | Application and network engines |
| --- | --- |
| Android | Kotlin, Jetpack Compose, and Hilt. Android 6.0 and later (`minSdk 23`, `targetSdk 34`). The bundled `libwg-go.so` runs WireGuard and AmneziaWG. Xray uses AndroidLibXrayLite in a separate `:xray` process and requires Android 7.0 or later. |
| Windows x64 | The Kotlin and Compose Multiplatform desktop app bundles Java, Xray, and Wintun. Device-wide WireGuard and AmneziaWG use their installed Windows clients. |
| Linux x64 | The same Compose desktop app bundles Java and Xray for isolated tests. Device-wide WireGuard and AmneziaWG use the installed `wg-quick` and `awg-quick` tools. System DNS changes use `systemd-resolved`. |

The desktop and Android apps share profile parsing, config export, and network
measurement code. Desktop engine installation, privilege prompts, profile
storage, and build commands are covered in the desktop guide.
[Desktop setup and build guide](desktop/README.md)

## Build and test

Use JDK 17. The Android build also requires Android SDK 34. Run these commands
from the repository root.

```bash
./gradlew testDebugUnitTest assembleDebug lintDebug
./gradlew assembleRelease
./gradlew assembleRelease -Pabi=armeabi-v7a,arm64-v8a
```

The default release builds one APK for ARM and x86, with both 32-bit and 64-bit
ABIs. `-Pabi` accepts a comma-separated list and produces a split APK for each
requested ABI. The split configuration keeps incremental builds from reusing
native libraries from a previous ABI selection. Use `gradlew.bat` on Windows.

Debug builds can use the local Android debug key. A release build requires the
release key to produce a signed APK that can update an existing WhiteGame
installation. [Android signing setup](keystore/README.md)

### Desktop

On Windows x64, build and test using PowerShell.

```powershell
.\gradlew.bat -p desktop test
.\desktop\package.ps1
```

On Linux x64, run the packaging script. It runs the desktop tests and packages
the app.

```bash
bash desktop/package-linux.sh
```

Both packaging scripts verify the downloaded Xray archive's SHA-256 digest.
The resulting archives are under `dist/`. The provisioning server has its own
Python regression suite and an isolated WireGuard integration test.
[Server validation](server/README.md#validation)

## Release pipeline

One workflow, [`pipeline.yml`](.github/workflows/pipeline.yml), takes every change
from test to release. Nobody edits version numbers by hand.

| Event | What runs |
| --- | --- |
| Pull request to `main` | All tests. Nothing is published. |
| Push to `main` | All tests, then a release when every job passes. |
| Push that changes only docs (`*.md`, `docs/`, issue templates) | Nothing. Docs never create a release. |
| Manual run (**Run workflow**) | Same as a push, with a choice of `patch`, `minor` or `major` bump. |

1. **Choose version** reads the newest `v*` tag and picks the next version
   (patch by default). `versionCode` is `(major * 1000000 + minor * 1000 + patch) * 10`,
   so it always increases; per-ABI APKs add 1 to 4 to it (`armeabi-v7a`, `arm64-v8a`,
   `x86`, `x86_64`) so every APK of a release has its own code. [`stamp-version.sh`](.github/stamp-version.sh) writes
   both into the Android and desktop builds for that run only; the repository
   files are not rewritten.
2. **Tests** run in parallel: Android unit tests, lint and debug build; the
   provisioning server on Python 3.10 and 3.12 (Ubuntu and Windows); a real
   WireGuard integration test in a network namespace; the Windows desktop build
   with native DNS, WireGuard and Xray/Wintun integration; Linux desktop tests
   and native network tests on Ubuntu 24.04 and 26.04.
3. **Sign, tag and publish** builds the universal APK and one APK per ABI with the
   release key from repository secrets, checks every APK's signing certificate
   against the pinned SHA-256 digest, creates the `v<version>` tag on the tested
   commit and publishes the APKs and desktop packages with generated notes.

Runs on `main` queue instead of overlapping, so two pushes never claim the same
version. [Signing secrets](keystore/README.md) · [Pipeline runs](https://github.com/WhiteDNS/whitegame/actions/workflows/pipeline.yml)
## Networking and measurements

- **Network optimizer.** **Analyze network** sends eight probes over the app's
  current network path, reports average, minimum and maximum latency and loss,
  rates the connection and suggests a DNS resolver to apply. Game-specific route
  comparisons live in **Network → Games**.
- **Game and DNS tests.** Android checks installed packages against built-in
  game catalogs and can enrich matches with Google Play metadata. Desktop
  scans installed Steam titles and, on Windows,
  Epic Games titles and registered apps that match the catalog. Game
  comparisons measure HTTPS connection setup and use one reachable catalog
  host for all routes. DNS rankings send real DNS queries and count invalid or
  missing responses as failures. Android's DNS-only mode uses a local VPN to
  route DNS. Desktop changes and restores the system resolver.
  [Bundled game catalogs](app/src/main/assets)
- **Endpoint scans.** Select a standard single-peer full-tunnel WireGuard
  profile. Enter one `host:port` or `[IPv6]:port` per line. Each probe completes
  HTTPS over authenticated WireGuard using Xray. **Use best** saves the
  selected endpoint for the next connection. The measured time includes
  handshake and HTTPS connection setup. On Android the test requires
  Android 7.0 or later.
- **Profiles and export.** Android's Xray engine handles VLESS, VMess, Trojan,
  and Shadowsocks links. WhiteGame imports `wireguard://` and `wg://` links
  with dual-stack addresses, WARP Reserved bytes, and supported AmneziaWG
  settings, including CPA and I1–I5 packet expressions. The bundled Android
  AmneziaWG engine supports 3.1 header and keepalive settings. Export a saved
  WireGuard, AmneziaWG, or WARP profile as a `.conf` file or QR code.
- **Cloudflare WARP.** **Tunnels → WARP setup / endpoint scan** opens the terms,
  generates keys locally, and registers the public key. The app can test
  endpoints returned by registration on Android 7.0 and later and save the
  fastest endpoint that completes a probe. WhiteGame reuses an existing
  generated profile. Manual profile import is available if registration
  fails. On Android, a protected UDP adapter adds WARP's three Reserved
  bytes. Reserved requires standard WireGuard message headers and zero
  handshake padding. AmneziaWG signature and junk packets pass through
  the adapter unchanged. [WARP registration reference](https://github.com/ViRb3/wgcf/blob/master/cloudflare/api.go)
- **Self-hosted WireGuard.** The app generates and retains its private key,
  then registers its public key over HTTPS. The provisioning service assigns
  an address and registers the peer on your WireGuard interface. To use a
  manually generated key, register its public key on the server.
  [Server deployment and API guide](server/README.md)

## Source layout

| Path | Contents |
| --- | --- |
| [Android connection](app/src/main/java/com/whitegame/app/connection) | WireGuard and AmneziaWG lifecycle, DNS forwarding, provisioning, and profile import and export |
| [Android Xray](app/src/main/java/com/whitegame/app/xray) | Xray config building, VPN service, and probes |
| [Network measurement](app/src/main/java/com/whitegame/app/network) | Route and DNS probes, Cloudflare speed tests, and region analysis |
| [Catalogs and subscriptions](app/src/main/java/com/whitegame/app/data) | Bundled and remote catalogs, subscriptions, and Play Store metadata |
| [Android UI](app/src/main/java/com/whitegame/app/ui) | Compose screens, components, and theme |
| [JNI shim](app/src/main/java/org/amnezia/awg) | The native engine uses this package and class name for its JNI symbols. |
| [Android native libraries](app/src/main/jniLibs) · [Xray AAR](app/libs/libv2ray.aar) | Prebuilt WireGuard and AmneziaWG libraries and AndroidLibXrayLite |
| [Desktop](desktop) | Compose Multiplatform app, Windows and Linux network integration, desktop tests, and packaging scripts |
| [Provisioning server](server) | WireGuard enrollment API, tests, and Linux deployment configuration |

## Third-party code

See the repository's third-party notice for the bundled Android WireGuard and
AmneziaWG libraries. Desktop packages include the upstream Xray license, and the
Windows package includes the Wintun license. WireGuard is a registered
trademark of Jason A. Donenfeld. [Third-party notices](NOTICE.md)
· [Desktop Xray release](https://github.com/XTLS/Xray-core/releases/tag/v26.11.9)
