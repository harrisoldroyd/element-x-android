#!/usr/bin/env bash
# Build the signed harrisoldroyd fork APK (applicationId io.element.android.x.hx).
# Signing material lives outside the repo in ~/.config/hermes-private/android/.
set -euo pipefail

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SECRETS="${HX_ANDROID_SECRETS:-$HOME/.config/hermes-private/android/keystore.properties}"

export JAVA_HOME="${JAVA_HOME:-$HOME/.hermes/tools/jdk-21.0.13.1+2}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export PATH="$JAVA_HOME/bin:$PATH"

# The properties file is user-provided shell syntax; source it to preserve quoting,
# exports, escapes, and variable expansion. Only this explicit dynamic path is exempt.
set -a
# shellcheck disable=SC1090
. "$SECRETS"
set +a
# shellcheck disable=SC2154
export HX_ANDROID_STOREFILE="$storeFile"
# shellcheck disable=SC2154
export HX_ANDROID_STOREPASSWORD="$storePassword"
# shellcheck disable=SC2154
export HX_ANDROID_KEYID="$keyId"
# shellcheck disable=SC2154
export HX_ANDROID_KEYPASSWORD="$keyPassword"

cd "$REPO_DIR"
exec ./gradlew :app:assembleFdroidRelease "$@"
