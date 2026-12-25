#!/usr/bin/env python3
"""Fail-closed audit of Chaquopy's embedded ARM64 curl-cffi runtime in APKs."""
import io
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

ANDROID_SYSTEM_LIBS = {
    "libc.so", "libm.so", "libdl.so", "liblog.so", "libz.so",
    "libandroid.so", "libjnigraphics.so", "libEGL.so", "libGLESv1_CM.so",
    "libGLESv2.so", "libOpenSLES.so", "libaaudio.so", "libvulkan.so",
    "libmediandk.so", "libnativewindow.so", "libsync.so", "libcamera2ndk.so",
    "libstdc++.so", "libatomic.so",
}
EXPECTED_MACHINE = {"arm64-v8a": "AArch64", "x86_64": "Advanced Micro Devices X86-64"}


def run_readelf(readelf, flag, path):
    proc = subprocess.run(
        [readelf, flag, str(path)], text=True, stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT, check=False,
    )
    if proc.returncode:
        raise RuntimeError(f"readelf {flag} failed for {path}: {proc.stdout[-2000:]}")
    return proc.stdout


def expand_archive(raw, prefix, depth=0):
    """Read Chaquopy archives recursively; .imy files are ZIP containers."""
    if depth > 4:
        raise RuntimeError(f"Chaquopy archive nesting exceeds safety limit at {prefix}")
    try:
        with zipfile.ZipFile(io.BytesIO(raw)) as archive:
            result = {}
            for name in archive.namelist():
                if name.endswith("/"):
                    continue
                data = archive.read(name)
                full_name = f"{prefix}!/{name}"
                result[full_name] = data
                if name.lower().endswith((".imy", ".im", ".zip")) and data[:4] == b"PK\x03\x04":
                    result.update(expand_archive(data, full_name, depth + 1))
            return result
    except zipfile.BadZipFile:
        return {prefix: raw}


def archive_entries(apk, member):
    with zipfile.ZipFile(apk) as outer:
        raw = outer.read(member)
    return expand_archive(raw, member)


def selected_requirement_archives(apk, abi):
    with zipfile.ZipFile(apk) as outer:
        return {
            name: outer.read(name)
            for name in outer.namelist()
            if name.endswith((".imy", ".im")) and (
                name.endswith("requirements-common.imy")
                or name.endswith(f"requirements-{abi}.imy")
                or name.endswith("requirements-common.im")
                or name.endswith(f"requirements-{abi.replace(chr(45), chr(95))}.im")
            )
        }


def extract_so_payload(apk, temp, abi):
    payload = {}
    with zipfile.ZipFile(apk) as outer:
        for name in outer.namelist():
            if name.endswith(".so"):
                payload[name] = outer.read(name)
    for archive_name, raw in selected_requirement_archives(apk, abi).items():
        payload.update({
            name: data for name, data in expand_archive(raw, archive_name).items()
            if name.lower().endswith(".so")
        })
    paths = {}
    for index, (name, raw) in enumerate(payload.items()):
        path = temp / f"{index}_{Path(name.split('!/')[-1]).name}"
        path.write_bytes(raw)
        paths[name] = path
    return paths


def verify_elfs(apk, abi, readelf):
    expected = EXPECTED_MACHINE[abi]
    with tempfile.TemporaryDirectory(prefix="zyro-elf-") as td:
        paths = extract_so_payload(apk, Path(td), abi)
        if not paths:
            raise RuntimeError(f"{apk}: no native shared libraries found")
        sonames = set()
        soname_hashes = {}
        elf_info = {}
        curl_libs = []
        for name, path in paths.items():
            header = run_readelf(readelf, "-h", path)
            machine = re.search(r"Machine:\s*(.+)", header)
            if not machine or expected not in machine.group(1):
                raise RuntimeError(f"{apk}: wrong ELF machine for {name}: {machine.group(1) if machine else 'unknown'}")
            dynamic = run_readelf(readelf, "-d", path)
            needed = re.findall(r"Shared library: \[(.+?)\]", dynamic)
            soname_match = re.search(r"Library soname: \[(.+?)\]", dynamic)
            soname = soname_match.group(1) if soname_match else Path(name.split("!/")[-1]).name
            sonames.add(soname)
            digest = __import__("hashlib").sha256(path.read_bytes()).hexdigest()
            if soname in soname_hashes and soname_hashes[soname] != digest:
                raise RuntimeError(f"{apk}: conflicting native libraries share SONAME {soname}")
            soname_hashes[soname] = digest
            elf_info[name] = (path, needed)
            print(f"ELF: {name}")
            print(f"  Machine: {machine.group(1) if machine else 'UNKNOWN'}")
            print(f"  SONAME: {soname}")
            print(f"  DT_NEEDED: {needed}")
            if "curl" in name.lower() and name.lower().endswith(".so"):
                curl_libs.append((name, path))
        available = sonames | {Path(name.split("!/")[-1]).name for name in paths}
        missing = []
        for name, (_, needed) in elf_info.items():
            for dependency in needed:
                if dependency not in available and dependency not in ANDROID_SYSTEM_LIBS:
                    missing.append((name, dependency))
        if missing:
            raise RuntimeError(f"{apk}: unresolved DT_NEEDED dependencies: {missing[:30]}")
        if not curl_libs:
            raise RuntimeError(f"{apk}: no native libcurl/libcurl-impersonate shared object found")
        symbol_found = False
        for name, path in curl_libs:
            symbols = run_readelf(readelf, "-Ws", path)
            if re.search(r"\bcurl_easy_impersonate\b", symbols):
                symbol_found = True
        if not symbol_found:
            raise RuntimeError(f"{apk}: curl_easy_impersonate symbol not found in native curl libraries")
        if any(dep in ("libssl.so", "libcrypto.so") for _, (_, deps) in elf_info.items() for dep in deps):
            print(f"WARNING: {apk}: native TLS libraries reference OpenSSL SONAMEs; checked dependency closure above")
        if any("liblzma.so" in deps for _, deps in elf_info.values()) and "liblzma.so" not in available:
            raise RuntimeError(f"{apk}: liblzma.so is required but not packaged")
        print(f"{apk}: ELF {abi} verified; {len(paths)} shared objects; all DT_NEEDED dependencies resolved")
        print(f"{apk}: curl native libraries: {[name for name, _ in curl_libs]}")
        print(f"{apk}: curl_easy_impersonate symbol: PRESENT")


def verify_arm64(apk, readelf):
    with zipfile.ZipFile(apk) as outer:
        members = set(outer.namelist())
    common = next((p for p in members if re.search(r"assets/chaquopy/requirements-common\.(?:imy|im)$", p)), None)
    arm = next((p for p in members if re.search(r"assets/chaquopy/requirements-arm64[-_]v8a\.(?:imy|im)$", p)), None)
    if not common or not arm:
        raise RuntimeError(f"{apk}: missing Chaquopy common/ARM64 requirements archive")
    common_files = archive_entries(apk, common)
    arm_files = archive_entries(apk, arm)
    all_files = {**common_files, **arm_files}
    if not any(re.search(r"(^|!/)yt_dlp/__init__\.pyc?$", n) for n in all_files):
        raise RuntimeError(
            f"{apk}: yt-dlp package missing; matching entries: "
            f"{[n for n in all_files if 'yt_dlp' in n.lower()][:80]}"
        )
    handler_sources = [
        data for name, data in all_files.items()
        if re.search(r"(^|!/)yt_dlp/networking/_curlcffi\.pyc?$", name)
    ]
    if not handler_sources:
        matches = [n for n in all_files if "curlcffi" in n.lower() or "yt_dlp/networking" in n.lower()]
        raise RuntimeError(
            f"{apk}: yt-dlp curl_cffi request-handler source missing from common+ARM64 "
            f"Chaquopy archives; related entries: {matches[:120]}"
        )
    handler_name = next(
        name for name in all_files
        if re.search(r"(^|!/)yt_dlp/networking/_curlcffi\.pyc?$", name)
    )
    handler_raw = handler_sources[0]
    handler_source = handler_raw.decode("utf-8", "replace")
    if handler_name.endswith(".pyc"):
        # Chaquopy compiles pure-Python packages to bytecode; identifiers and
        # constants remain embedded as marshal string constants.
        marker_groups = {
            "request-handler registration": (b"register_rh",),
            "CurlCFFIRH class": (b"CurlCFFIRH",),
            "browser target map": (b"BROWSER_TARGETS", b"_SUPPORTED_IMPERSONATE_TARGET_MAP"),
            "Chrome 152 target": (b"chrome152",),
        }
        for label, alternatives in marker_groups.items():
            if not any(marker in handler_raw for marker in alternatives):
                raise RuntimeError(f"{apk}: compiled yt-dlp handler missing {label} marker")
    else:
        for marker in ("@register_rh", "class CurlCFFIRH", "BROWSER_TARGETS"):
            if marker not in handler_source:
                raise RuntimeError(f"{apk}: yt-dlp curl_cffi handler registration marker missing: {marker}")
        if "chrome152" not in handler_source:
            raise RuntimeError(f"{apk}: yt-dlp runtime does not expose Chrome 152 target")
    print(f"{apk}: yt-dlp CurlCFFIRH registration source: PRESENT")
    print(f"{apk}: yt-dlp Chrome 152 target source: PRESENT")
    package_files = set(all_files)
    print(f"{apk}: common/ARM64 cffi/curl-related entries: {[n for n in package_files if 'cffi' in n.lower() or 'curl' in n.lower()][:160]}")
    required = {
        "curl_cffi Python package": any(re.search(r"(^|!/)curl_cffi/", n) for n in package_files),
        "cffi Python package": any(re.search(r"(^|!/)cffi/", n) for n in package_files),
        # Chaquopy may place ABI-tagged native wheel members in the common
        # requirements archive. Their actual ELF machine is verified below.
        "_cffi_backend native extension": any("_cffi_backend" in n and n.endswith(".so") for n in all_files),
        "curl-cffi wrapper native extension": any("curl_cffi" in n and n.endswith(".so") for n in all_files),
    }
    for label, present in required.items():
        print(f"{apk}: {label}: {'PRESENT' if present else 'MISSING'}")
        if not present:
            raise RuntimeError(f"{apk}: mandatory ARM64 payload missing: {label}")
    native_names = [n for n in all_files if n.endswith(".so")]
    if not any("curl" in n.lower() and "_wrapper" in n.lower() for n in native_names):
        raise RuntimeError(f"{apk}: no native curl-cffi wrapper shared object in Chaquopy archives")
    # Android's official wheel may statically link libcurl-impersonate into
    # curl_cffi/_wrapper.abi3.so rather than ship a separate libcurl .so.
    # verify_elfs requires curl_easy_impersonate to be exported by that native
    # shared object and validates its AArch64 machine and DT_NEEDED closure.
    verify_elfs(apk, "arm64-v8a", readelf)


def main():
    readelf = shutil.which("readelf")
    if not readelf:
        raise SystemExit("ERROR: readelf is required; install binutils before APK verification")
    arm_apks = sorted(Path("dist").glob("*arm64-v8a*.apk"))
    if not arm_apks:
        raise SystemExit("ERROR: no ARM64 APK found in dist/")
    for apk in arm_apks:
        verify_arm64(apk, readelf)
    x86_apks = sorted(Path("dist").glob("*x86_64*.apk"))
    if x86_apks:
        for apk in x86_apks:
            verify_elfs(apk, "x86_64", readelf)
        print("x86_64 APK: curl-cffi is intentionally not required; ARM64 is the impersonation-enabled release ABI")
    else:
        print("x86_64 APK: not present")
    runner = Path("ytdlp/src/main/python/ytdlp_runner.py").read_text(encoding="utf-8")
    for marker in ("CurlCFFIRH", "chrome-152", "curl_cffi_handler_registered", "_apply_provider_impersonation"):
        if marker not in runner:
            raise RuntimeError(f"runner is missing required curl-cffi integration marker: {marker}")
    print("Runner source: curl-cffi handler diagnostics and provider impersonation integration present")


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:
        print(f"FATAL Android Python runtime verification: {type(exc).__name__}: {exc}", file=sys.stderr)
        raise
