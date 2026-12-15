#!/usr/bin/env bash
# Signs a MusicKit developer token (ADR 0017): the ES256 JWT that Apple Music's API and
# MusicKit for Android accept from this app. Reads the MusicKit private key's text (.p8)
# from MUSICKIT_PRIVATE_KEY, with MUSICKIT_KEY_ID and APPLE_TEAM_ID, and prints the token.
# The key is written only to a private temporary file that is removed on exit.
# Apple accepts tokens for at most six months; MUSICKIT_TOKEN_DAYS (default 180) sets it.
set -euo pipefail

: "${MUSICKIT_PRIVATE_KEY:?MUSICKIT_PRIVATE_KEY must hold the MusicKit .p8 key text}"
: "${MUSICKIT_KEY_ID:?MUSICKIT_KEY_ID must hold the MusicKit key ID}"
: "${APPLE_TEAM_ID:?APPLE_TEAM_ID must hold the Apple Developer team ID}"
days="${MUSICKIT_TOKEN_DAYS:-180}"
[[ "$MUSICKIT_KEY_ID" =~ ^[A-Z0-9]{10}$ ]] || { echo "MUSICKIT_KEY_ID is not a 10-character key ID" >&2; exit 1; }
[[ "$APPLE_TEAM_ID" =~ ^[A-Z0-9]{10}$ ]] || { echo "APPLE_TEAM_ID is not a 10-character team ID" >&2; exit 1; }
[[ "$days" =~ ^[0-9]+$ ]] && ((days >= 1 && days <= 182)) || { echo "MUSICKIT_TOKEN_DAYS must be 1 to 182" >&2; exit 1; }

b64url() { openssl base64 -A | tr '+/' '-_' | tr -d '='; }

key=$(mktemp)
trap 'rm -f "$key"' EXIT
(umask 077; printf '%s\n' "$MUSICKIT_PRIVATE_KEY" > "$key")
grep -q 'BEGIN PRIVATE KEY' "$key" || { echo "MUSICKIT_PRIVATE_KEY is not the .p8 file's text" >&2; exit 1; }

now=$(date +%s)
header=$(printf '{"alg":"ES256","kid":"%s","typ":"JWT"}' "$MUSICKIT_KEY_ID" | b64url)
claims=$(printf '{"iss":"%s","iat":%d,"exp":%d}' "$APPLE_TEAM_ID" "$now" $((now + days * 86400)) | b64url)

# OpenSSL signs in DER (two INTEGERs); a JWT carries r and s as 32 raw bytes each.
signature=$(printf '%s' "$header.$claims" | openssl dgst -sha256 -sign "$key" -keyform PEM \
  | openssl asn1parse -inform DER | sed -n 's/.*INTEGER *://p' \
  | while read -r part; do
      part="${part#"${part%%[!0]*}"}"
      printf '%064s' "$part" | tr ' ' 0
    done)
[ "${#signature}" -eq 128 ] || { echo "Signing failed: is the key a P-256 MusicKit key?" >&2; exit 1; }
# printf turns the \xHH escapes into raw bytes (NULs included) straight into the pipe.
# shellcheck disable=SC2059
printf '%s.%s.%s\n' "$header" "$claims" "$(printf "$(sed 's/../\\x&/g' <<< "$signature")" | b64url)"
