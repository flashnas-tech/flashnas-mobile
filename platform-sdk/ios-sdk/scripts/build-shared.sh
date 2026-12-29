#!/bin/sh
set -eu

# The Kotlin IDE plugin may have already built the framework for this Xcode invocation.
if [ "${OVERRIDE_KOTLIN_BUILD_IDE_SUPPORTED:-NO}" = "YES" ]; then
    exit 0
fi

if [ -z "${JAVA_HOME:-}" ]; then
    JAVA_HOME=$(/usr/libexec/java_home -v 21 2>/dev/null) || JAVA_HOME=$(/usr/libexec/java_home -v 17)
    export JAVA_HOME
fi
java_version=$("$JAVA_HOME/bin/java" -version 2>&1 | sed -n '1s/.*version "\([0-9]*\).*/\1/p')
case "$java_version" in
    17|21) ;;
    *) echo "error: Set JAVA_HOME to JDK 17 or 21 for the Xcode Gradle bridge (current: $java_version)." >&2; exit 1 ;;
esac

# Resolve through the existing project link; never recreate or move it.
cd "${SRCROOT:?Xcode must supply SRCROOT}/../.."
set -- :shared:embedAndSignAppleFrameworkForXcode
if [ "${FLASH_CLIENT_OFFLINE:-0}" = "1" ]; then
    set -- "$@" --offline
fi
exec ./gradlew "$@"
