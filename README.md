# Immensly

An original, open-source Android app-cloning tool: creates independently installable
copies of apps already on your device, each with its own package name so it can run
side by side with the original and other clones.

Built from scratch for this project. No code was decompiled or copied from any
commercial app; the only inputs used were the publicly documented AOSP binary-XML wire
format and this project's own design.

## How it works (APK repackaging)

Unlike a virtualization/sandbox engine (e.g. VirtualApp), this tool produces a real,
separately installed APK for each clone:

1. Read the target app's installed APK (`ApplicationInfo.sourceDir` — readable without
   root, the same way any app can read another app's public base APK).
2. Parse its compiled `AndroidManifest.xml` as binary AXML and patch it **in place**:
   - `<manifest package>` → a new, unique package name.
   - `<application android:label>` → new display name.
   - Relative component names (`android:name=".Foo"`) are fully qualified using the
     **original** package name, since the actual compiled code in `classes.dex` is left
     untouched — only the installed app's identity changes, not its real class
     namespace. Already-fully-qualified names are left alone for the same reason.
   - `<provider android:authorities>` gets a per-clone suffix so multiple clones can be
     installed without authority collisions.
   - `<uses-permission>` elements you choose to strip are **structurally deleted** from
     the XML node tree (not just neutralized) by `ElementPruner`, which walks the node
     chunk stream and drops a whole start→end subtree while copying everything else
     through byte-for-byte, then fixes up the outer chunk's total size.
   - Custom launcher icon: `ManifestPatcher.findApplicationIconResourceId()` resolves
     the `<application android:icon>` attribute to its resource id, `ResourceTableIndex`
     resolves that id against `resources.arsc` to the icon's file path(s) per
     density/config, and `IconReplacer` overwrites those zip entries' raw bytes with a
     user-picked image — `resources.arsc` itself is never touched. Adaptive icons
     (`mipmap-anydpi-v26/ic_launcher.xml` pointing at separate vector foreground/
     background layers) aren't rewritten yet; see roadmap below.
3. Repackage the zip, dropping the original v1 signing files.
4. Re-sign with a self-signed key this app generates once and reuses for every clone
   (`axml-core`'s `KeystoreManager`, via Bouncy Castle + Google's own `apksig` library).
5. Hand the resulting APK to the system installer (`PackageInstaller` / `ACTION_VIEW`
   with `REQUEST_INSTALL_PACKAGES`).

See `axml-core/src/main/java/com/immensly/axml/` for the binary-XML engine
(`StringPool`, `ManifestPatcher`) and `axml-core/src/main/java/com/immensly/apk/` for
the zip/orchestration layer.

## Project layout

- `axml-core/` — pure-JVM module (no Android dependency, unit-testable with plain
  `gradlew test`): binary AndroidManifest.xml parser/rewriter, zip rewriting, signing.
- `app/` — Android app (Jetpack Compose): lists launchable apps, lets you pick one and
  a few options, and builds/installs the clone.

## Building

Requires Android SDK (`ANDROID_HOME` or `local.properties` → `sdk.dir`), platform 35,
build-tools 35.0.0, JDK 11+.

```
./gradlew :axml-core:test     # pure-JVM unit tests, no SDK needed
./gradlew :app:assembleDebug
```

## Feature roadmap

Implemented (MVP):
- [x] Multi-clone via unique package name per clone
- [x] Custom app label
- [x] Custom app icon (file-based bitmap icons; adaptive-icon XML not yet supported)
- [x] True structural permission removal (whole-element deletion, not neutralization)
- [x] Provider authority de-duplication
- [x] Self-signed re-signing (v1/v2/v3)

Not yet implemented — tracked here rather than promised as done:
- [ ] Adaptive icon support (`mipmap-anydpi-v26/ic_launcher.xml` foreground/background layers)
- [ ] Structural component removal (activities/services/receivers) using the same `ElementPruner` mechanism as permissions — not yet exposed via `CloneRequest`/UI
- [ ] Identity spoofing (Android ID, IMEI-class identifiers, locale, timezone) — requires runtime hooking or bytecode patching of `classes.dex`, not manifest-level
- [ ] Location spoofing
- [ ] App lock (PIN/biometric) and decoy icon — needs injecting a gate `Activity` into the clone, i.e. `classes.dex` patching
- [ ] Incognito/auto-wipe data on exit
- [ ] Per-clone proxy/VPN routing
- [ ] Dark mode / UI forcing, screenshot/recording blocking
- [ ] Zipalign-correct output (current rewriter preserves original compression but doesn't re-align; fine for most devices, may matter for apps targeting very new API levels with uncompressed native libs)

## Legal note

Only clone apps you own or are authorized to modify. Re-signing changes an app's
identity; many apps (banking, payment, anything with attestation/SafetyNet checks) will
refuse to run under a different signature, by design.
