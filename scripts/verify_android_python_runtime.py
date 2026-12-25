#!/usr/bin/env python3
"""Inspect Chaquopy package archives embedded in release APKs."""
import io
import sys
import zipfile
from pathlib import Path


def names_from_nested(apk, member):
    with zipfile.ZipFile(apk) as outer:
        raw = outer.read(member)
    with zipfile.ZipFile(io.BytesIO(raw)) as inner:
        return inner.namelist()


def verify(apk):
    with zipfile.ZipFile(apk) as outer:
        members = set(outer.namelist())
    common = next((p for p in members if p.endswith("assets/chaquopy/requirements-common.imy")), None)
    arm = next((p for p in members if p.endswith("assets/chaquopy/requirements-arm64-v8a.imy")), None)
    x86 = next((p for p in members if p.endswith("assets/chaquopy/requirements-x86_64.imy")), None)
    if not common or not arm:
        raise RuntimeError(f"{apk}: missing Chaquopy common/ARM64 package archive")
    common_names = names_from_nested(apk, common)
    arm_names = names_from_nested(apk, arm)
    if not any("yt_dlp" in n for n in common_names):
        raise RuntimeError(f"{apk}: yt-dlp package missing from common archive")
    curl_py = any(n.startswith("curl_cffi/") for n in arm_names)
    cffi_py = any(n.startswith("cffi/") for n in arm_names)
    cffi_native = any("_cffi_backend" in n and n.endswith(".so") for n in arm_names)
    curl_native = any(n.endswith(".so") and ("curl_cffi" in n or "libcurl" in n) for n in arm_names)
    print(
        f"{apk}: yt-dlp=present ARM64 curl_cffi_python={curl_py} "
        f"cffi_python={cffi_py} cffi_backend_so={cffi_native} curl_native_so={curl_native}"
    )
    if curl_py and cffi_py and cffi_native and curl_native:
        print(f"{apk}: ARM64 curl_cffi/cffi/native payloads are embedded (runtime import/linker/TLS still unverified)")
    else:
        print(f"{apk}: ARM64 impersonation payload incomplete; inspect dependency probe and use urllib fallback")
    if x86:
        x86_names = names_from_nested(apk, x86)
        print(f"{apk}: x86_64 archive entries={len(x86_names)} (curl_cffi is optional on this ABI)")


if __name__ == "__main__":
    files = list(Path("dist").glob("*arm64-v8a.apk"))
    if not files:
        sys.exit("No ARM64 APK found in dist/")
    for apk in files:
        verify(apk)
