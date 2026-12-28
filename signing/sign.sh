#!/usr/bin/env bash
# Signs an APK with the private key of LimeAI, which is only in the GitHub secret LIMEAI_SIGNING.
# Phones with Android 9 or newer get the new key, and "lineage" proves to them that it follows the
# old one, so the app updates without losing anything. Android 8 only knows the old key.
# Usage: LIMEAI_SIGNING=password:base64-of-the-keystore signing/sign.sh in.apk out.apk
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
NEW=88989164d9cb746958db707c32b52a0c4ac016939bc09e9036369974f481b698
OLD=67e45951dcf7cc472d0768293a02c3be586c26f5c1505212913d9a7eb5fdb7d9
stop() { echo "::error::$1"; exit 1; }

# A copied secret easily gets a line break or a space.
secret=$(printf %s "${LIMEAI_SIGNING:-}" | tr -d '[:space:]')
[ -n "$secret" ] || stop "The secret LIMEAI_SIGNING is missing. Add it in Settings > Secrets and variables > Actions."
[[ $secret == *:* ]] || stop "The secret LIMEAI_SIGNING is not complete. Copy the whole text of the file."
[ -z "${GITHUB_ACTIONS:-}" ] || echo "::add-mask::${secret%%:*}"

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
chmod 700 "$work"
printf %s "${secret%%:*}" > "$work/pass"
printf %s "${secret#*:}" | base64 -d > "$work/new.p12" 2>/dev/null || stop "The secret LIMEAI_SIGNING is not complete. Copy the whole text of the file."
printf limeai2026 > "$work/old"

tools=$(ls -d "${ANDROID_HOME:?}"/build-tools/* | sort -V | tail -1)
"$tools/apksigner" sign --out "$work/out.apk" --v4-signing-enabled false \
    --min-sdk-version 26 --rotation-min-sdk-version 28 --lineage "$here/lineage" \
    --ks "$here/../app/limeai-signing.jks" --ks-key-alias limeai --ks-pass "file:$work/old" \
    --next-signer --ks "$work/new.p12" --ks-key-alias limeai --ks-pass "file:$work/pass" \
    "$1" || stop "Signing did not work. Check the secret LIMEAI_SIGNING."

# A wrong key would lock every user out of updates, so nothing is released without this check.
signer() { "$tools/apksigner" verify --print-certs --min-sdk-version "$1" --max-sdk-version "$2" "$work/out.apk" | grep -oE 'SHA-256 digest: [0-9a-f]{64}' | head -1 | cut -d' ' -f3; }
[ "$(signer 28 36)" = "$NEW" ] || stop "The APK does not have the new key."
[ "$(signer 26 27)" = "$OLD" ] || stop "The APK does not have the old key for Android 8."
cp "$work/out.apk" "$2"
echo "Signed with the new key"
