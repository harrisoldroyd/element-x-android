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

# shellcheck disable=SC1090
set -a; . "$SECRETS"; set +a
export HX_ANDROID_STOREFILE="$storeFile"
export HX_ANDROID_STOREPASSWORD="$storePassword"
export HX_ANDROID_KEYID="$keyId"
export HX_ANDROID_KEYPASSWORD="$keyPassword"

cd "$REPO_DIR"
exec ./gradlew :app:assembleFdroidRelease "$@"
