#!/usr/bin/env bash
set -euo pipefail

# Fetches prebuilt PRoot (Termux APT: proot + loader + libtalloc + libandroid-shmem)
# and native Android-Bionic BusyBox (Termux APT: busybox + libbusybox + libandroid-selinux + pcre2)
# into app/src/main/jniLibs/<abi>/ so Android 10–15 (targetSdk 34) can execute them safely from nativeLibraryDir.
# Binaries are left untouched (zero patchelf mutations, avoiding ELF/PT_PHDR corruption on aarch64);
# versioned SONAME symlinks (libtalloc.so.2, libbusybox.so.<ver>) are created in filesDir/linux/proot-libs at runtime.

ROOT_DIR="${1:-$(pwd)}"
JNILIBS_DIR="$ROOT_DIR/app/src/main/jniLibs"
TMP_ROOT="$(mktemp -d)"
trap 'rm -rf "$TMP_ROOT"' EXIT

TERMUX_REPO="https://packages.termux.dev/apt/termux-main"

find_deb_filename() {
    local packages_file="$1"
    local pkg_name="$2"
    awk -v target="$pkg_name" '
        /^Package: / { in_pkg = ($2 == target) }
        in_pkg && /^Filename: / { print $2; exit }
    ' "$packages_file"
}

fetch_for_abi() {
    local android_abi="$1"
    local termux_arch="$2"

    local out_dir="$JNILIBS_DIR/$android_abi"
    mkdir -p "$out_dir"

    if [ -f "$out_dir/libproot.so" ] &&
       [ -f "$out_dir/libproot-loader.so" ] &&
       [ -f "$out_dir/libtalloc.so" ] &&
       [ -f "$out_dir/libbusybox.so" ] &&
       [ -f "$out_dir/libbbcore.so" ] &&
       [ -f "$out_dir/libandroid-selinux.so" ] &&
       [ -f "$out_dir/libpcre2-8.so" ]; then
        echo "[$android_abi] Runtime binaries already present; skipping fetch."
        return 0
    fi

    echo "=== Fetching Linux runtime for $android_abi ($termux_arch) ==="
    local work="$TMP_ROOT/$android_abi"
    mkdir -p "$work"

    # Fetch Termux APT Packages index
    local pkg_index="$work/Packages"
    curl -fsSL "$TERMUX_REPO/dists/stable/main/binary-$termux_arch/Packages" -o "$pkg_index"

    for pkg in proot libtalloc libandroid-shmem busybox libandroid-selinux pcre2; do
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

    # Locate and copy Termux binaries/libs into jniLibs/<abi>/lib*.so (unmodified ELF!)
    local proot_bin loader_bin loader32_bin talloc_lib shmem_lib
    local bb_bin bb_core selinux_lib pcre2_lib
    proot_bin="$(find "$work/extract-proot" -type f -name 'proot' | head -n1 || true)"
    loader_bin="$(find "$work/extract-proot" -type f -name 'loader' | head -n1 || true)"
    loader32_bin="$(find "$work/extract-proot" -type f -name 'loader32' | head -n1 || true)"
    talloc_lib="$(find "$work/extract-libtalloc" -type f -name 'libtalloc.so*' | head -n1 || true)"
    shmem_lib="$(find "$work/extract-libandroid-shmem" -type f -name 'libandroid-shmem.so*' | head -n1 || true)"
    bb_bin="$(find "$work/extract-busybox" -type f -name 'busybox' | head -n1 || true)"
    bb_core="$(find "$work/extract-busybox" -type f -name 'libbusybox.so*' | head -n1 || true)"
    selinux_lib="$(find "$work/extract-libandroid-selinux" -type f -name 'libandroid-selinux.so*' | head -n1 || true)"
    pcre2_lib="$(find "$work/extract-pcre2" -type f -name 'libpcre2-8.so*' | head -n1 || true)"

    if [ -z "$proot_bin" ] || [ -z "$loader_bin" ] || [ -z "$talloc_lib" ] || [ -z "$bb_bin" ] || [ -z "$bb_core" ]; then
        echo "ERROR: Missing core proot/talloc/busybox files for $android_abi" >&2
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

    cp -f "$bb_bin" "$out_dir/libbusybox.so"
    cp -f "$bb_core" "$out_dir/libbbcore.so"
    if [ -n "$selinux_lib" ]; then
        cp -f "$selinux_lib" "$out_dir/libandroid-selinux.so"
    fi
    if [ -n "$pcre2_lib" ]; then
        cp -f "$pcre2_lib" "$out_dir/libpcre2-8.so"
    fi

    chmod 0755 "$out_dir"/*.so
    ls -lh "$out_dir"
}

fetch_for_abi "arm64-v8a" "aarch64"
fetch_for_abi "x86_64" "x86_64"
