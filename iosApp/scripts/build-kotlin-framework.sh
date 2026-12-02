#!/bin/sh
# Xcode "Compile Kotlin Framework" build phase: builds the MobiDeckShared static framework
# (:shared:app) for the SDK / architecture / configuration Xcode is building, and places it
# under shared/app/build/xcode-frameworks/$CONFIGURATION/$SDK_NAME (see FRAMEWORK_SEARCH_PATHS).
set -e

if [ "YES" = "$OVERRIDE_KOTLIN_BUILD_IDE_SUPPORTED" ]; then
  echo "Skipping Gradle build task invocation due to OVERRIDE_KOTLIN_BUILD_IDE_SUPPORTED environment variable set to \"YES\""
  exit 0
fi

# Xcode does not inherit the shell profile: fall back to Android Studio's bundled JDK.
if [ -z "$JAVA_HOME" ]; then
  for candidate in \
    "/Applications/Android Studio.app/Contents/jbr/Contents/Home" \
    "$HOME/Applications/Android Studio.app/Contents/jbr/Contents/Home"; do
    if [ -x "$candidate/bin/java" ]; then
      export JAVA_HOME="$candidate"
      break
    fi
  done
fi
if [ -z "$JAVA_HOME" ] && /usr/libexec/java_home >/dev/null 2>&1; then
  export JAVA_HOME="$(/usr/libexec/java_home)"
fi

cd "$SRCROOT/.."
./gradlew :shared:app:embedAndSignAppleFrameworkForXcode
