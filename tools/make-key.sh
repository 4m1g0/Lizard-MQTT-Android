#!/bin/bash
# Makes the key that signs the versions for the public. Run it once, yourself, in a terminal: it asks for a password that nobody else has to see.
#   tools/make-key.sh [name of the key, lizard by default]
# All the keys go in one file outside the repository, with one password: ~/.android-keys/lizard.p12
set -euo pipefail
umask 077
name=${1:-lizard}
folder=${LIZARD_KEYS:-$HOME/.android-keys}
file=$folder/lizard.p12
settings=$folder/lizard.properties
keytool=${JAVA_HOME:-$HOME/Android/jdk}/bin/keytool
[ -x "$keytool" ] || keytool=keytool
mkdir -p "$folder"; chmod 700 "$folder"

if [ -e "$file" ]; then
  read -rsp "Password of $file: " LIZARD_PASSWORD; echo
  export LIZARD_PASSWORD
  "$keytool" -list -keystore "$file" -storepass:env LIZARD_PASSWORD >/dev/null || { echo "That is not the password."; exit 1; }
  if "$keytool" -list -keystore "$file" -storepass:env LIZARD_PASSWORD -alias "$name" >/dev/null 2>&1; then
    echo "The key $name is already there: nothing was changed."; exit 1
  fi
else
  read -rsp "New password (12 characters or more, keep it in your password manager): " LIZARD_PASSWORD; echo
  read -rsp "Again: " again; echo
  [ "$LIZARD_PASSWORD" = "$again" ] || { echo "They are not the same: nothing was made."; exit 1; }
  [ ${#LIZARD_PASSWORD} -ge 12 ] || { echo "Too short: nothing was made."; exit 1; }
  # Java reads the settings file as Latin-1 and gives a meaning to the backslash.
  [[ $LIZARD_PASSWORD =~ ^[[:graph:]]+$ && $LIZARD_PASSWORD != *\\* && -z $(printf %s "$LIZARD_PASSWORD" | LC_ALL=C tr -d '\41-\176') ]] ||
    { echo "Only letters without accents, numbers and signs, without spaces or backslashes: nothing was made."; exit 1; }
  export LIZARD_PASSWORD
fi

# The name can be read by anybody in the APK. 30 years: Google Play asks for a key that is valid after 2033.
"$keytool" -genkeypair -keystore "$file" -storetype PKCS12 -storepass:env LIZARD_PASSWORD -alias "$name" \
  -keyalg RSA -keysize 4096 -validity 10950 -dname "CN=4m1g0, O=Lizard Apps"
printf 'storeFile=%s\nstorePassword=%s\n' "$file" "$LIZARD_PASSWORD" > "$settings"
chmod 600 "$file" "$settings"

echo; echo "Done. Copy now $file to two places that are not this computer. Its fingerprint:"
"$keytool" -list -v -keystore "$file" -storepass:env LIZARD_PASSWORD -alias "$name" | grep SHA256: | tail -1
