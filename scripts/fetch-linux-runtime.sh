#!/usr/bin/env bash
set -euo pipefail

# Fetches prebuilt PRoot (Termux APT: proot + loader + libtalloc + libandroid-shmem)
# and statically linked BusyBox (Alpine v3.20 busybox-static) into app/src/main/jniLibs/<abi>/
# so Android 10–15 (targetSdk 34) can execute them safely from nativeLibraryDir.

ROOT_DIR="${1:-$(pwd)}"
JNILIBS_DIR="$ROOT_DIR/app/src/main/jniLibs"
TMP_ROOT="$(mktemp -d)"
trap 'rm -rf "$TMP_ROOT"' EXIT

TERMUX_REPO="https://packages.termux.dev/apt/termux-main"
ALPINE_REPO="https://dl-cdn.alpinelinux.org/alpine/v3.20/main"

find_deb_filename() {
    local packages_file="$1"
    local pkg_name="$2"
    awk -v target="$pkg_name" '
        /^Package: / { in_pkg = ($2 == target) }
        in_pkg && /^Filename: / { print $2; exit }
    ' "$packages_file"
}

find_alpine_pkg() {
    local index_file="$1"
    local pkg_name="$2"
    awk -v target="$pkg_name" '
        BEGIN { RS=""; FS="\n" }
        {
            pkg=""; ver=""
            for (i=1; i<=NF; i++) {
                if ($i ~ /^P:/) pkg=substr($i, 3)
                if ($i ~ /^V:/) ver=substr($i, 3)
            }
            if (pkg == target && ver != "") {
                print pkg "-" ver ".apk"
                exit
            }
        }
    ' "$index_file"
}

fetch_for_abi() {
    local android_abi="$1"
    local termux_arch="$2"
    local alpine_arch="$3"

    local out_dir="$JNILIBS_DIR/$android_abi"
    mkdir -p "$out_dir"

    if [ -f "$out_dir/libproot.so" ] && [ -f "$out_dir/libproot-loader.so" ] && [ -f "$out_dir/libtalloc.so" ] && [ -f "$out_dir/libbusybox.so" ]; then
        echo "[$android_abi] Runtime binaries already present; skipping fetch."
        return 0
    fi

    echo "=== Fetching Linux runtime for $android_abi ($termux_arch / $alpine_arch) ==="
    local work="$TMP_ROOT/$android_abi"
    mkdir -p "$work"

    # 1. Fetch Termux APT Packages index
    local pkg_index="$work/Packages"
    curl -fsSL "$TERMUX_REPO/dists/stable/main/binary-$termux_arch/Packages" -o "$pkg_index"

    for pkg in proot libtalloc libandroid-shmem; do
        local rel_path
        rel_path="$(find_deb_filename "$pkg_index" "$pkg")"
        if [ -z "$rel_path" ]; then
            echo "WARNING: Package $pkg not found for $termux_arch"
            continue
        fi
        local deb_file="$work/${pkg}.deb"
        echo "Downloading $pkg -> $rel_path"
        curl -fsSL "$TERMUX_REPO/$rel_path" -o "$deb_file"
        mkdir -p "$work/extract-$pkg"
        dpkg-deb -x "$deb_file" "$work/extract-$pkg"
    done

    # Locate and copy Termux binaries/libs into jniLibs/<abi>/lib*.so
    local proot_bin loader_bin loader32_bin talloc_lib shmem_lib
    proot_bin="$(find "$work/extract-proot" -type f -name 'proot' | head -n1 || true)"
    loader_bin="$(find "$work/extract-proot" -type f -name 'loader' | head -n1 || true)"
    loader32_bin="$(find "$work/extract-proot" -type f -name 'loader32' | head -n1 || true)"
    talloc_lib="$(find "$work/extract-libtalloc" -type f -name 'libtalloc.so*' | head -n1 || true)"
    shmem_lib=""
    if [ -d "$work/extract-libandroid-shmem" ]; then
        shmem_lib="$(find "$work/extract-libandroid-shmem" -type f -name 'libandroid-shmem.so*' | head -n1 || true)"
    fi

    if [ -z "$proot_bin" ] || [ -z "$loader_bin" ] || [ -z "$talloc_lib" ]; then
        echo "ERROR: Missing core proot/loader/talloc files for $android_abi" >&2
        exit 1
    fi

    cp -f "$proot_bin" "$out_dir/libproot.so"
    cp -f "$loader_bin" "$out_dir/libproot-loader.so"
    if [ -n "$loader32_bin" ]; then
        cp -f "$loader32_bin" "$out_dir/libproot-loader32.so"
    fi
    cp -f "$talloc_lib" "$out_dir/libtalloc.so"
    if [ -n "$shmem_lib" ]; then
        cp -f "$shmem_lib" "$out_dir/libandroid-shmem.so"
    fi

    # Patch ELF SONAME / DT_NEEDED so Android's nativeLibraryDir finds libtalloc.so & libandroid-shmem.so
    if command -v patchelf >/dev/null 2>&1; then
        local needed
        needed="$(readelf -d "$out_dir/libproot.so" | awk -F'[][]' '/NEEDED/{print $2}')"
        echo "[$android_abi] libproot.so initial NEEDED:"
        echo "$needed"
        for dep in $needed; do
            case "$dep" in
                libtalloc.so*)
                    if [ "$dep" != "libtalloc.so" ]; then
                        patchelf --replace-needed "$dep" "libtalloc.so" "$out_dir/libproot.so"
                    fi
                    ;;
                libandroid-shmem.so*)
                    if [ "$dep" != "libandroid-shmem.so" ]; then
                        patchelf --replace-needed "$dep" "libandroid-shmem.so" "$out_dir/libproot.so"
                    fi
                    ;;
            esac
        done
        patchelf --set-rpath '$ORIGIN' "$out_dir/libproot.so" || true
        patchelf --set-soname "libtalloc.so" "$out_dir/libtalloc.so" || true
        if [ -f "$out_dir/libandroid-shmem.so" ]; then
            patchelf --set-soname "libandroid-shmem.so" "$out_dir/libandroid-shmem.so" || true
        fi
        echo "[$android_abi] libproot.so patched NEEDED:"
        readelf -d "$out_dir/libproot.so" | awk -F'[][]' '/NEEDED/{print "  - " $2}'
    else
        echo "ERROR: patchelf is required to prepare libproot.so for Android jniLibs" >&2
        exit 1
    fi

    # 2. Fetch Alpine static BusyBox (zero runtime dependencies)
    curl -fsSL "$ALPINE_REPO/$alpine_arch/APKINDEX.tar.gz" -o "$work/APKINDEX.tar.gz"
    tar -xzf "$work/APKINDEX.tar.gz" -C "$work" APKINDEX
    local bb_apk
    bb_apk="$(find_alpine_pkg "$work/APKINDEX" "busybox-static")"
    if [ -z "$bb_apk" ]; then
        echo "ERROR: busybox-static not found in Alpine index for $alpine_arch" >&2
        exit 1
    fi
    echo "Downloading Alpine static busybox -> $bb_apk"
    curl -fsSL "$ALPINE_REPO/$alpine_arch/$bb_apk" -o "$work/busybox.apk"
    mkdir -p "$work/extract-bb"
    tar -xzf "$work/busybox.apk" -C "$work/extract-bb" 2>/dev/null || true
    local bb_bin
    bb_bin="$(find "$work/extract-bb" -type f -name 'busybox.static' | head -n1 || true)"
    if [ -z "$bb_bin" ]; then
        echo "ERROR: busybox.static missing inside $bb_apk" >&2
        exit 1
    fi
    cp -f "$bb_bin" "$out_dir/libbusybox.so"

    chmod 0755 "$out_dir"/*.so
    ls -lh "$out_dir"
}

fetch_for_abi "arm64-v8a" "aarch64" "aarch64"
fetch_for_abi "x86_64" "x86_64" "x86_64"
