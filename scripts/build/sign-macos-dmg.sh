#!/bin/bash
set -euo pipefail

# Signs the .app inside a DMG, rebuilds the DMG, signs the DMG, notarizes it, and staples the ticket.
# Usage: sign-macos-dmg.sh <path-to-dmg>

DMG_PATH="${1:?Usage: sign-macos-dmg.sh <path-to-dmg>}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ENTITLEMENTS="${SCRIPT_DIR}/macos-entitlements.plist"

: "${APPLE_SIGNING_IDENTITY:?APPLE_SIGNING_IDENTITY is required}"
: "${APPLE_NOTARY_KEY_PATH:?APPLE_NOTARY_KEY_PATH is required}"
: "${APPLE_NOTARY_KEY_ID:?APPLE_NOTARY_KEY_ID is required}"
: "${APPLE_NOTARY_ISSUER_ID:?APPLE_NOTARY_ISSUER_ID is required}"

WORK_DIR="$(mktemp -d "${RUNNER_TEMP}/dmg-sign.XXXXXX")"
MOUNT_DIR="${WORK_DIR}/mount"
STAGE_DIR="${WORK_DIR}/stage"
mkdir -p "${MOUNT_DIR}" "${STAGE_DIR}"

cleanup() {
  if mount | grep -q "${MOUNT_DIR}"; then
    hdiutil detach "${MOUNT_DIR}" -force >/dev/null 2>&1 || true
  fi
  rm -rf "${WORK_DIR}"
}
trap cleanup EXIT

echo "> Attaching ${DMG_PATH}"
hdiutil attach "${DMG_PATH}" -nobrowse -readonly -mountpoint "${MOUNT_DIR}"

APP_PATH="$(find "${MOUNT_DIR}" -maxdepth 1 -name '*.app' -print -quit)"
if [ -z "${APP_PATH}" ]; then
  echo "Error: No .app bundle found inside ${DMG_PATH}" >&2
  exit 1
fi
APP_NAME="$(basename "${APP_PATH}")"
STAGED_APP="${STAGE_DIR}/${APP_NAME}"

echo "> Copying ${APP_NAME} to staging"
ditto "${APP_PATH}" "${STAGED_APP}"
hdiutil detach "${MOUNT_DIR}"

echo "> Signing Mach-O binaries inside ${APP_NAME}"
while IFS= read -r -d '' bin; do
  if file "${bin}" | grep -q "Mach-O"; then
    codesign --force --options runtime --entitlements "${ENTITLEMENTS}" --timestamp --sign "${APPLE_SIGNING_IDENTITY}" "${bin}"
  fi
done < <(find "${STAGED_APP}/Contents" -type f -perm +111 -print0)

while IFS= read -r -d '' lib; do
  codesign --force --options runtime --entitlements "${ENTITLEMENTS}" --timestamp --sign "${APPLE_SIGNING_IDENTITY}" "${lib}"
done < <(find "${STAGED_APP}/Contents" -type f \( -name '*.dylib' -o -name '*.jnilib' \) -print0)

echo "> Signing ${APP_NAME}"
codesign --force --options runtime --entitlements "${ENTITLEMENTS}" --timestamp --sign "${APPLE_SIGNING_IDENTITY}" "${STAGED_APP}"
codesign --verify --deep --strict --verbose=2 "${STAGED_APP}"

echo "> Rebuilding ${DMG_PATH}"
ln -s /Applications "${STAGE_DIR}/Applications"
rm -f "${DMG_PATH}"
hdiutil create -volname "freerouting" -srcfolder "${STAGE_DIR}" -ov -format UDZO "${DMG_PATH}"

echo "> Signing ${DMG_PATH}"
codesign --force --timestamp --sign "${APPLE_SIGNING_IDENTITY}" "${DMG_PATH}"

echo "> Notarizing ${DMG_PATH}"
xcrun notarytool submit "${DMG_PATH}" \
  --key "${APPLE_NOTARY_KEY_PATH}" \
  --key-id "${APPLE_NOTARY_KEY_ID}" \
  --issuer "${APPLE_NOTARY_ISSUER_ID}" \
  --wait

echo "> Stapling notarization ticket to ${DMG_PATH}"
xcrun stapler staple "${DMG_PATH}"
xcrun stapler validate "${DMG_PATH}"
