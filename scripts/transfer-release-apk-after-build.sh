#!/data/data/com.termux/files/usr/bin/sh

set -eu

if [ "$#" -ne 2 ]; then
    echo "Usage: $0 <gradle-pid> <gradle-log>" >&2
    exit 2
fi

build_pid=$1
build_log=$2
project_dir=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
apk_dir="$project_dir/app/build/outputs/apk/release"
download_dir=/storage/emulated/0/Download
destination="$download_dir/Mihon-Local.apk"
transfer_log="$project_dir/../.cache/mihon-local-apk-transfer.log"

log() {
    message=$1
    printf '%s %s\n' "$(date '+%Y-%m-%d %H:%M:%S %z')" "$message" >> "$transfer_log"
}

mkdir -p "$(dirname -- "$transfer_log")" "$download_dir"
log "Waiting for Gradle PID $build_pid; log: $build_log"

while kill -0 "$build_pid" 2>/dev/null; do
    if grep -q '^BUILD SUCCESSFUL' "$build_log" || grep -q '^BUILD FAILED' "$build_log"; then
        break
    fi
    sleep 2
done

if ! grep -q '^BUILD SUCCESSFUL' "$build_log"; then
    log "Gradle did not report success; leaving the existing download untouched"
    exit 1
fi

abi=$(getprop ro.product.cpu.abi 2>/dev/null || true)
case "$abi" in
    arm64-v8a) apk_name=app-arm64-v8a-release.apk ;;
    armeabi-v7a) apk_name=app-armeabi-v7a-release.apk ;;
    x86) apk_name=app-x86-release.apk ;;
    x86_64) apk_name=app-x86_64-release.apk ;;
    *) apk_name=app-universal-release.apk ;;
esac

source_apk="$apk_dir/$apk_name"
if [ ! -s "$source_apk" ]; then
    source_apk="$apk_dir/app-universal-release.apk"
fi
if [ ! -s "$source_apk" ]; then
    log "No ABI-specific or universal release APK was found; leaving the existing download untouched"
    exit 1
fi

temporary="$download_dir/.Mihon-Local.apk.$$.tmp"
trap 'rm -f "$temporary"' EXIT
trap 'exit 1' HUP INT TERM
if ! cp -- "$source_apk" "$temporary"; then
    log "Copy failed; leaving the existing download untouched"
    exit 1
fi
sync
if ! cmp -s "$source_apk" "$temporary"; then
    log "Copied APK differs from the build output; leaving the existing download untouched"
    exit 1
fi

signer="$project_dir/../android-sdk/build-tools/36.0.0/apksigner"
if [ -x "$signer" ] && ! "$signer" verify "$temporary" >/dev/null 2>&1; then
    log "APK signature verification failed; leaving the existing download untouched"
    exit 1
fi

if ! mv -f -- "$temporary" "$destination"; then
    log "Atomic move failed; leaving the existing download untouched"
    exit 1
fi
trap - EXIT HUP INT TERM
sha256=$(sha256sum "$destination" | cut -d ' ' -f 1)
log "Copied $source_apk to $destination; bytes=$(wc -c < "$destination" | tr -d ' '); sha256=$sha256"
