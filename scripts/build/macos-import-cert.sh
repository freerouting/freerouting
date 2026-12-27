#!/bin/bash
set -euo pipefail

# Imports APPLE_DEVELOPER_ID_P12_BASE64 into a temporary macOS keychain and
# writes APPLE_SIGNING_IDENTITY and APPLE_NOTARY_KEY_PATH to GITHUB_ENV.

: "${APPLE_DEVELOPER_ID_P12_BASE64:?APPLE_DEVELOPER_ID_P12_BASE64 is required}"
: "${APPLE_DEVELOPER_ID_P12_PASSWORD:?APPLE_DEVELOPER_ID_P12_PASSWORD is required}"
: "${APPLE_NOTARY_KEY_BASE64:?APPLE_NOTARY_KEY_BASE64 is required}"
: "${APPLE_NOTARY_KEY_ID:?APPLE_NOTARY_KEY_ID is required}"
: "${APPLE_NOTARY_ISSUER_ID:?APPLE_NOTARY_ISSUER_ID is required}"

KEYCHAIN_PATH="${RUNNER_TEMP}/release-signing.keychain-db"
KEYCHAIN_PASSWORD="$(openssl rand -hex 16)"
P12_PATH="${RUNNER_TEMP}/developer_id.p12"
NOTARY_KEY_PATH="${RUNNER_TEMP}/AuthKey_${APPLE_NOTARY_KEY_ID}.p8"

echo "${APPLE_DEVELOPER_ID_P12_BASE64}" | base64 --decode > "${P12_PATH}"
echo "${APPLE_NOTARY_KEY_BASE64}" | base64 --decode > "${NOTARY_KEY_PATH}"
chmod 600 "${P12_PATH}" "${NOTARY_KEY_PATH}"

security create-keychain -p "${KEYCHAIN_PASSWORD}" "${KEYCHAIN_PATH}"
security set-keychain-settings -lut 21600 "${KEYCHAIN_PATH}"
security unlock-keychain -p "${KEYCHAIN_PASSWORD}" "${KEYCHAIN_PATH}"

security import "${P12_PATH}" \
  -P "${APPLE_DEVELOPER_ID_P12_PASSWORD}" \
  -A \
  -t cert \
  -f pkcs12 \
  -k "${KEYCHAIN_PATH}"

security set-key-partition-list -S apple-tool:,apple:,codesign: -s -k "${KEYCHAIN_PASSWORD}" "${KEYCHAIN_PATH}"
security list-keychains -d user -s "${KEYCHAIN_PATH}"

SIGNING_IDENTITY=$(security find-identity -v -p codesigning "${KEYCHAIN_PATH}" | grep "Developer ID Application" | head -n 1 | sed -E 's/.*"([^"]+)".*/\1/')
if [ -z "${SIGNING_IDENTITY}" ]; then
  echo "Error: Could not find 'Developer ID Application' identity in imported keychain." >&2
  exit 1
fi

echo "Imported signing identity: ${SIGNING_IDENTITY}"
{
  echo "APPLE_SIGNING_IDENTITY=${SIGNING_IDENTITY}"
  echo "APPLE_NOTARY_KEY_PATH=${NOTARY_KEY_PATH}"
  echo "APPLE_KEYCHAIN_PATH=${KEYCHAIN_PATH}"
} >> "${GITHUB_ENV}"
