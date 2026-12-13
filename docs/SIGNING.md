# Signing and notarizing release builds

Status: **not set up yet.** `desktopApp/build.gradle.kts` and `.github/workflows/release.yml` build unsigned
DMG, MSI and DEB installers. This note covers what signing buys on each platform, what it costs, and how to
wire it in.

> The Compose Desktop Gradle property names below can change between Compose Multiplatform versions.
> Check them against the Compose docs for the version in `gradle/libs.versions.toml` before relying on them.

## Recommendation

1. **macOS: sign and notarize.** Recent macOS versions make unsigned apps hard to open, so this is the
   biggest barrier for users. It costs $99/year.
2. **Windows: ship unsigned for now.** Publish SHA-256 checksums and add a README note about the SmartScreen
   warning. Apply to the **SignPath Foundation** for free open-source code signing once the repo is public and
   active, or use **Azure Trusted Signing** (about $10/month) if you want to sign yourself.
3. **Linux:** no signing needed. Publish checksums, optionally GPG-signed.

## macOS

Without a Developer ID signature and notarization, Gatekeeper blocks the app, and users have to override it
by hand in System Settings.

### One-time setup (you)

1. Join the **Apple Developer Program** ($99/year) at developer.apple.com.
2. Create a **Developer ID Application** certificate, either in the developer account or in Xcode → Settings →
   Accounts → Manage Certificates. Install it in your login keychain.
3. Create an **app-specific password** for your Apple ID at appleid.apple.com (used for notarization).
4. Note your **Team ID** (shown in the developer account).

### Gradle

Extend the existing `macOS { }` block in `desktopApp/build.gradle.kts`:

```kotlin
macOS {
    bundleID = "com.financeapp.desktop"
    signing {
        sign.set(true)
        identity.set("Developer ID Application: Your Name (TEAMID)")
    }
    notarization {
        appleID.set(providers.environmentVariable("NOTARIZE_APPLE_ID"))
        password.set(providers.environmentVariable("NOTARIZE_PASSWORD"))
        teamID.set(providers.environmentVariable("NOTARIZE_TEAM_ID"))
    }
    entitlementsFile.set(project.file("entitlements.plist"))
    runtimeEntitlementsFile.set(project.file("runtime-entitlements.plist"))
}
```

The hardened runtime that notarization requires needs JVM entitlements. Create
`desktopApp/entitlements.plist` (and the same content as `runtime-entitlements.plist`):

```xml
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>com.apple.security.cs.allow-jit</key><true/>
    <key>com.apple.security.cs.allow-unsigned-executable-memory</key><true/>
    <key>com.apple.security.cs.disable-library-validation</key><true/>
</dict>
</plist>
```

### Build, notarize, check

```bash
NOTARIZE_APPLE_ID=you@example.com NOTARIZE_PASSWORD=app-specific-password NOTARIZE_TEAM_ID=TEAMID \
  ./gradlew :desktopApp:notarizeDmg
spctl -a -vv "desktopApp/build/compose/binaries/main/app/Finance App.app"   # should say "accepted"
```

Local packaging on a Homebrew JDK may need `-Pcompose.desktop.packaging.checkJdkVendor=false`.

## Windows

### What signing buys

- **No "unknown publisher" warning.** Unsigned MSIs show SmartScreen's "Windows protected your PC" screen,
  and users must click "More info → Run anyway".
- **SmartScreen reputation that lasts.** Reputation attaches to a signed publisher, so warnings fade as
  downloads grow. Unsigned files build reputation per file, which resets with every release.
- **Proof the installer is yours.** This matters more once the project is popular enough to be faked.

### Why it is weak value early on

- A paid certificate does **not** remove the SmartScreen warning at once; reputation still has to build. The
  old instant-trust advantage of EV certificates has largely gone, so check current Microsoft guidance before
  paying for one.
- Early users of an open-source app on GitHub are used to clicking past SmartScreen, and can build from
  source or check checksums.

### Options, cheapest first

| Option | Cost | Notes |
|---|---|---|
| Unsigned + SHA-256 checksums | Free | Fine to start with; explain the SmartScreen prompt in the README. |
| SignPath Foundation | Free for qualifying OSS | Signs from GitHub Actions; apply once the repo is public and active. |
| Azure Trusted Signing | About $10/month | Microsoft's managed signing; has a GitHub Action. |
| OV/EV certificate from a CA | About $200–400/year | Now usually on a hardware token or cloud HSM. |

### Signing the MSI

After `packageMsi`, sign it with `signtool` (or the SignPath / Trusted Signing GitHub Action):

```powershell
signtool sign /fd SHA256 /tr http://timestamp.digicert.com /td SHA256 /a "Finance App-1.0.0.msi"
signtool verify /pa "Finance App-1.0.0.msi"
```

## Linux

No signing is required for `.deb` files downloaded from a release page. Publish a `SHA256SUMS` file with each
release, optionally GPG-signed (`gpg --detach-sign --armor SHA256SUMS`).

## CI (`.github/workflows/release.yml`)

Store these as GitHub Actions secrets:

| Secret | Used for |
|---|---|
| `MACOS_CERT_P12_BASE64` | Developer ID Application certificate, exported as .p12 and base64-encoded |
| `MACOS_CERT_PASSWORD` | The .p12 export password |
| `NOTARIZE_APPLE_ID`, `NOTARIZE_PASSWORD`, `NOTARIZE_TEAM_ID` | Notarization |
| Windows signing secrets | Depend on the option chosen (SignPath, Trusted Signing or a certificate) |

On the macOS runner, before `notarizeDmg`:

```bash
echo "$MACOS_CERT_P12_BASE64" | base64 --decode > cert.p12
security create-keychain -p ci build.keychain
security default-keychain -s build.keychain
security unlock-keychain -p ci build.keychain
security import cert.p12 -k build.keychain -P "$MACOS_CERT_PASSWORD" -T /usr/bin/codesign
security set-key-partition-list -S apple-tool:,apple: -s -k ci build.keychain
rm cert.p12
```

Never commit certificates, .p12 files or passwords to the repo.

## Checklist

- [ ] Enroll in the Apple Developer Program
- [ ] Create and install the Developer ID Application certificate
- [ ] Create the app-specific password; note the Team ID
- [ ] Add `signing`, `notarization` and the entitlements files to `desktopApp/build.gradle.kts`
- [ ] Notarize a DMG locally and check it with `spctl`
- [ ] Add the secrets and signing steps to `release.yml`
- [ ] Publish SHA-256 checksums with every release
- [ ] Windows: add a README note on SmartScreen; apply to SignPath Foundation once the repo is public
