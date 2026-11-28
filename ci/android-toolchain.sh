#!/usr/bin/env bash
set -euo pipefail

mode=${1:?usage: android-toolchain.sh build|instrumentation}
case "$mode" in build|instrumentation) ;; *) exit 2 ;; esac
root=${RUNNER_TEMP:?RUNNER_TEMP is required}/prplus-toolchain
cache="$root/archives"
sdk="$root/sdk"
jdk="$root/jdk"
mkdir -p "$cache" "$sdk/platforms" "$sdk/build-tools" "$jdk"

# These Google SDK downloads were checked against the publisher's repository
# metadata before the SHA-256 values below were recorded. See docs/TESTING.md.
archive() {
    local url="$1" expected="$2" file="$cache/${1##*/}"
    if [[ ! -f "$file" ]]; then
        curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' \
            --connect-timeout 20 --max-time 180 --retry 2 --retry-max-time 90 \
            --output "$file.part" "$url"
        mv "$file.part" "$file"
    fi
    printf '%s  %s\n' "$expected" "$file" | sha256sum --check --strict
}

repo=https://dl.google.com/android/repository
jdk_name=OpenJDK21U-jdk_x64_linux_hotspot_21.0.13.1_2.tar.gz
archive "https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13.1%2B2/$jdk_name" \
    bb8a93f9ae6e7a693b2b721e85dbeff26ae1a77447985a8d7afcdd9c7cf6222e
archive "$repo/platform-36_r02.zip" \
    37607369a28c5b640b3a7998868d45898ebcb777565a0e85f9acf36f29631d2e
archive "$repo/build-tools_r35_linux.zip" \
    bd3a4966912eb8b30ed0d00b0cda6b6543b949d5ffe00bea54c04c81e1561d88

tar -xzf "$cache/$jdk_name" --strip-components=1 -C "$jdk"
unzip -oq "$cache/platform-36_r02.zip" -d "$sdk/platforms"
mkdir -p "$root/unpack-build-tools"
unzip -oq "$cache/build-tools_r35_linux.zip" -d "$root/unpack-build-tools"
mv -T "$root/unpack-build-tools/android-15" "$sdk/build-tools/35.0.0"
rmdir "$root/unpack-build-tools"

archive "$repo/platform-tools_r37.0.3-linux.zip" \
    214548146cadb2ca3508143d8a1d4be4c59de5bb837253e3ede89ed74cf450d1
unzip -oq "$cache/platform-tools_r37.0.3-linux.zip" -d "$sdk"

if [[ "$mode" == instrumentation ]]; then
    archive "$repo/emulator-linux_x64-16982698.zip" \
        cebcc36022e052ac1fa438466ada142d9e4c04dca8127758c3e195a3d5cc42e0
    archive "$repo/sys-img/android/x86_64-36_r02.zip" \
        e1b9d9fb665001ef27b16e57d8762a2d54aec6bff617e17506edb8676667b9da
    unzip -oq "$cache/emulator-linux_x64-16982698.zip" -d "$sdk"
    mkdir -p "$sdk/system-images/android-36/default"
    unzip -oq "$cache/x86_64-36_r02.zip" -d "$sdk/system-images/android-36/default"
fi
# Retain the installed tools, not also their large compressed archives on a hosted runner.
if [[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_ENVIRONMENT:-}" == github-hosted ]]; then
    rm -f -- "$cache/$jdk_name" "$cache/platform-36_r02.zip" "$cache/build-tools_r35_linux.zip" \
        "$cache/platform-tools_r37.0.3-linux.zip" "$cache/emulator-linux_x64-16982698.zip" "$cache/x86_64-36_r02.zip"
fi

"$jdk/bin/javac" -version
printf '%s  %s\n' ad16bca46cb71bb5887c546860d93992aeee35c1fdaf4a242b0a612375d937e0 \
    gradle/wrapper/gradle-wrapper.jar | sha256sum --check --strict
grep -Fxq 'distributionSha256Sum=94da89692fc3ca6d2d0ce6bb48548762ea0f1897ba444286f5c7f3759c7af651' \
    gradle/wrapper/gradle-wrapper.properties
grep -Fxq 'distributionUrl=https\://services.gradle.org/distributions/gradle-8.14.8-bin.zip' \
    gradle/wrapper/gradle-wrapper.properties

{
    printf 'JAVA_HOME=%s\n' "$jdk"
    printf 'ANDROID_HOME=%s\n' "$sdk"
    printf 'ANDROID_SDK_ROOT=%s\n' "$sdk"
} >> "${GITHUB_ENV:?GITHUB_ENV is required}"
