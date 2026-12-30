#!/usr/bin/env bash
# The Play bundle must be signed with the upload key Play knows, or Play refuses the upload.
# Prints only the certificate's public fingerprint, never the key or a password.
# Usage: KEYSTORE_PASSWORD=… KEY_ALIAS=… tools/check_upload_key.sh KEYSTORE_FILE
set -u
# The upload certificate registered in Play Console for app.kite.drive (public).
PLAY_SHA1="4A:2E:0B:DC:DF:37:2F:12:80:85:DA:FB:95:A5:5A:10:6C:6A:01:BC"
got=$(keytool -list -v -keystore "$1" -storepass:env KEYSTORE_PASSWORD -alias "$KEY_ALIAS" 2>/dev/null \
  | sed -n 's/^[[:space:]]*SHA1: //p' | head -n 1)
if [ -z "$got" ]; then
  echo "The saved upload key cannot be opened: check the secrets KEYSTORE_BASE64, KEYSTORE_PASSWORD and KEY_ALIAS."
  exit 1
fi
if [ "$got" != "$PLAY_SHA1" ]; then
  echo "Wrong upload key in the repository secrets: its SHA1 is $got, but Play expects $PLAY_SHA1."
  exit 1
fi
echo "The upload key is the one Play expects."
