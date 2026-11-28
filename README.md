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
- `hook/` — pure-JVM module compiled against `android.jar` stubs, written in plain Java
  (no kotlin-stdlib) so its output stays small and dependency-free. Its compiled classes
  are converted once with `d8` into a single prebuilt `immensly_hook.dex`, committed at
  `axml-core/src/main/resources/com/immensly/apk/immensly_hook.dex` and injected as an
  extra `classesN.dex` into any clone that enables a hook feature. See "Regenerating the
  hook dex" below.
- `app/` — Android app (Jetpack Compose): lists launchable apps, lets you pick one and
  a few options, and builds/installs the clone.

## Building

Requires Android SDK (`ANDROID_HOME` or `local.properties` → `sdk.dir`), platform 35,
build-tools 35.0.0, JDK 11+.

```
./gradlew :axml-core:test     # pure-JVM unit tests, no SDK needed
./gradlew :app:assembleDebug
```

### Regenerating the hook dex

The `hook` module's output isn't compiled by a normal Gradle Android build step (there's
no Android Gradle Plugin applied to it, by design — see above). After changing anything
under `hook/src/`, regenerate the committed dex manually:

```
./gradlew :hook:compileJava
<ANDROID_SDK>/build-tools/35.0.0/d8 --output hook/build/dex --min-api 21 \
    --lib <ANDROID_SDK>/platforms/android-35/android.jar \
    (Get-ChildItem hook/build/classes/java/main -Recurse -Filter *.class)
Copy-Item hook/build/dex/classes.dex axml-core/src/main/resources/com/immensly/apk/immensly_hook.dex -Force
```

## Feature roadmap

Implemented (MVP):
- [x] Multi-clone via unique package name per clone
- [x] Custom app label
- [x] Custom app icon (file-based bitmap icons; adaptive-icon XML not yet supported)
- [x] True structural permission removal (whole-element deletion, not neutralization)
- [x] Structural component removal (activities/services/receivers/providers), via the same `ElementPruner` mechanism, exposed through `CloneRequest.componentsToRemove`
- [x] Provider authority de-duplication
- [x] Self-signed re-signing (v1/v2/v3)

Implemented via dex injection (a brand-new `com.immensly.hook.HookApplication` and, for
app lock, a new `LockActivity` — neither ever touches the original app's own
`classes.dex` bytecode; `<application android:name>` is redirected to ours, and ours
delegates to the original Application class by reflection when one exists):
- [x] Locale override (`HookOptions.localeTag`, applied via `createConfigurationContext`)
- [x] Timezone override (`HookOptions.timeZoneId`, via `TimeZone.setDefault`)
- [x] Screenshot / screen-recording blocking (`FLAG_SECURE` on every Activity window)
- [x] Dark mode forcing (best-effort — only affects apps that branch on `-night`
  resource qualifiers; there's no general way to force a theme Android itself doesn't
  expose a switch for)
- [x] Incognito / auto-wipe on close (`IncognitoWipeService.onTaskRemoved` calling the
  public `ActivityManager.clearApplicationUserData()` API)
- [x] App lock (PIN gate) + decoy icon — `LauncherActivityLocator` finds the original
  launcher `<activity>`'s intent-filter, `ElementPruner.pruneAt` removes just that
  filter, and a new `LockActivity` (programmatic UI, no XML layouts) is installed as the
  new launcher; "decoy icon" reuses the existing custom-icon + custom-label features,
  since no new resource-table entries are needed
- [x] Per-clone proxy routing (`HookOptions.proxyHost/proxyPort/proxyType`) — sets
  `http(s).proxyHost/Port`/`socksProxyHost/Port` system properties and installs a
  process-wide `ProxySelector` in `HookApplication.attachBaseContext()`. Covers
  `java.net`/`HttpURLConnection`/default-OkHttp traffic only; raw sockets and native/NDK
  networking aren't intercepted (that would require a `VpnService`-based packet-capture
  stack — a materially different, far more invasive feature than everything else here).

Implemented via dex *rewriting* (unlike every feature above, this one does modify the
original app's own `classesN.dex` bytecode — see `axml-core/src/main/java/com/immensly/dex/IdentitySpoofRedirector.kt`):
- [x] Device-identifier spoofing — redirects the app's own calls to
  `TelephonyManager.getDeviceId/getImei/getMeid/getSubscriberId/getSimSerialNumber/getLine1Number`,
  `WifiInfo.getMacAddress`, `Settings.Secure.getString(_, ANDROID_ID)`, and
  `Build.getSerial()` to `com.immensly.hook.IdentitySpoof`, which returns a fake value
  deterministically derived from the clone's own (already-unique) package name. Built on
  [dexlib2](https://github.com/JesusFreke/smali) (Apache-2.0, the library behind
  baksmali/smali/apktool) rather than a hand-written dex editor — dex string/type/proto/
  method tables must stay strictly sorted and every reference into them re-indexed on
  any change, unlike AXML's append-only string pool, so depending on a proven
  implementation was far lower-risk than reinventing it. Only call-sites whose register
  layout is unchanged by the substitution are rewritten (no instruction insertion/
  removal, so branch offsets and try/catch ranges never need recomputing). Known limits:
  - `Build.SERIAL` **field** reads (`sget-object`, as opposed to the `Build.getSerial()`
    method) aren't rewritten — converting a field read into a method call needs code
    growth (inserting a call + move-result), out of scope for this pass.
  - Only literal method-reference call-sites are matched; reflection, method handles, or
    computed/obfuscated dispatch aren't traced.
  - Doesn't defeat SafetyNet/Play Integrity, which attest the device/app independently of
    these Java API call-sites.

Not yet implemented — tracked here rather than promised as done:
- [ ] Adaptive icon support (`mipmap-anydpi-v26/ic_launcher.xml` foreground/background layers)
- [ ] Location spoofing (mock location provider wiring per clone)
- [ ] Zipalign-correct output (current rewriter preserves original compression but doesn't re-align; fine for most devices, may matter for apps targeting very new API levels with uncompressed native libs)

## Legal note

Only clone apps you own or are authorized to modify. Re-signing changes an app's
identity; many apps (banking, payment, anything with attestation/SafetyNet checks) will
refuse to run under a different signature, by design. Device-identifier spoofing and
proxy routing in particular can be used to defeat an app's own anti-fraud/ban-evasion
checks — only use them on apps you own or are authorized to test.
