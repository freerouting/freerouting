#!/bin/bash
set -euo pipefail

# Signs a standalone macOS Mach-O CLI binary and notarizes it via a temporary ZIP.
# Usage: sign-macos-cli.sh <path-to-binary>

BIN_PATH="${1:?Usage: sign-macos-cli.sh <path-to-binary>}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ENTITLEMENTS="${SCRIPT_DIR}/macos-entitlements.plist"

: "${APPLE_SIGNING_IDENTITY:?APPLE_SIGNING_IDENTITY is required}"
: "${APPLE_NOTARY_KEY_PATH:?APPLE_NOTARY_KEY_PATH is required}"
: "${APPLE_NOTARY_KEY_ID:?APPLE_NOTARY_KEY_ID is required}"
: "${APPLE_NOTARY_ISSUER_ID:?APPLE_NOTARY_ISSUER_ID is required}"

echo "> Signing ${BIN_PATH}"
codesign --force --options runtime --entitlements "${ENTITLEMENTS}" --timestamp --sign "${APPLE_SIGNING_IDENTITY}" "${BIN_PATH}"
codesign --verify --strict --verbose=2 "${BIN_PATH}"

TMP_ZIP="${RUNNER_TEMP}/freerouting-cli-notary.zip"
rm -f "${TMP_ZIP}"
ditto -c -k --keepParent "${BIN_PATH}" "${TMP_ZIP}"

echo "> Notarizing ${BIN_PATH}"
xcrun notarytool submit "${TMP_ZIP}" \
  --key "${APPLE_NOTARY_KEY_PATH}" \
  --key-id "${APPLE_NOTARY_KEY_ID}" \
  --issuer "${APPLE_NOTARY_ISSUER_ID}" \
  --wait

rm -f "${TMP_ZIP}"
