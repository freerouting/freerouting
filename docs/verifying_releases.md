# Verifying Freerouting Releases

Starting with **Freerouting v2.7**, official release artifacts are signed and attested so you can confirm they were built by the `freerouting/freerouting` GitHub Actions workflows and have not been modified.

> **Note:** SignPath production signing (`release-signing`) activates once the SignPath Foundation certificate (`Release certificate 2026`) is issued. Prior releases and snapshot builds may not carry all platform signatures.

## 1. GitHub Artifact Attestations (All Release Assets)

Every release asset published by `publish-signed-release.yml` includes a GitHub build-provenance attestation (`actions/attest-build-provenance@v2`). With the [GitHub CLI](https://cli.github.com/) installed:

```bash
gh attestation verify freerouting-<version>.jar --repo freerouting/freerouting
gh attestation verify freerouting-<version>-windows-x64.msi --repo freerouting/freerouting
gh attestation verify freerouting-<version>-macos-arm64.dmg --repo freerouting/freerouting
gh attestation verify freerouting-<version>-linux-x64.AppImage --repo freerouting/freerouting
```

A valid result confirms the exact repository, workflow, and commit SHA that produced the file.

## 2. Java JAR (`jarsigner`)

Release JARs are signed through [SignPath Foundation](https://signpath.org/) (publisher: **Foxy Laboratories OÜ**). Using a JDK installation:

```bash
jarsigner -verify -verbose -certs freerouting-<version>.jar
```

Look for `jar verified.` in the output and check that the signer certificate belongs to **SignPath Foundation / Foxy Laboratories OÜ**.

## 3. Windows Installer & Executables (Authenticode)

The Windows installer (`.msi`), desktop launcher (`freerouting.exe`), and `freerouting-cli.exe` are Authenticode-signed via SignPath Foundation.

In PowerShell:

```powershell
Get-AuthenticodeSignature .\freerouting-<version>-windows-x64.msi | Format-List Status, SignerCertificate
Get-AuthenticodeSignature .\freerouting-cli.exe | Format-List Status, SignerCertificate
```

`Status` should be `Valid`. You can also right-click the file in Windows Explorer → **Properties** → **Digital Signatures**.

## 4. macOS DMG, App Bundle & CLI (Apple Developer ID)

macOS releases are signed with an Apple `Developer ID Application` certificate (**Foxy Laboratories OÜ**), notarized with `xcrun notarytool`, and stapled with `xcrun stapler`.

```bash
# Verify the DMG signature and Gatekeeper assessment
codesign --verify --verbose=2 freerouting-<version>-macos-arm64.dmg
spctl --assess --verbose --type open --context context:primary-signature freerouting-<version>-macos-arm64.dmg
xcrun stapler validate freerouting-<version>-macos-arm64.dmg

# Verify the installed .app bundle
codesign --verify --deep --strict --verbose=2 /Applications/Freerouting.app
spctl --assess --verbose --type execute /Applications/Freerouting.app

# Verify the standalone native CLI binary
codesign --verify --verbose=2 ./freerouting-cli
```

## 5. Docker Container Images (Sigstore Cosign)

Official container images pushed to `ghcr.io/freerouting/freerouting` by `.github/workflows/docker-release.yml` are signed with [Sigstore Cosign](https://docs.sigstore.dev/) using keyless GitHub Actions OIDC:

```bash
cosign verify ghcr.io/freerouting/freerouting:<version> \
  --certificate-identity-regexp='^https://github\.com/freerouting/freerouting/\.github/workflows/docker-release\.yml@.*$' \
  --certificate-oidc-issuer='https://token.actions.githubusercontent.com'
```

Replace `<version>` with a release tag (for example `2.7.0` or `latest`).

## 6. SHA-256 Checksums

Release archives such as `freerouting-cli-<version>-windows-x64.zip` are accompanied by `.sha256` files:

```bash
# Linux / macOS
sha256sum -c freerouting-cli-<version>-windows-x64.zip.sha256
```

```powershell
# Windows (PowerShell)
Get-FileHash .\freerouting-cli-<version>-windows-x64.zip -Algorithm SHA256
```

Compare the printed digest against the contents of the corresponding `.sha256` file.

## Reporting Verification Failures

If any verification command fails for an official download from [github.com/freerouting/freerouting/releases](https://github.com/freerouting/freerouting/releases), do not run the file. Open an issue at [github.com/freerouting/freerouting/issues/new/choose](https://github.com/freerouting/freerouting/issues/new/choose) with the exact download URL, filename, SHA-256 hash, and verification command output.
