#!/usr/bin/env python3
"""Shared pre-release verification gate for signed HMG-API mod packages.

Checks:
  1. Filename ends with .hmgapi.zip (unless --allow-legacy-name).
  2. Valid zip containing mod.json, META-HMGAPI/manifest.json, and META-HMGAPI/signature.
  3. Every file listed in META-HMGAPI/manifest.json exists and matches its SHA-256 digest.
  4. Author key UUID matches --expected-uuid (if provided).
  5. Cryptographic signature verifies with `hmgapi.engine.Signing verify` (when --engine-jar is found).
  6. For APK mods (when aapt is available):
     - APK versionName matches mod.json version.
     - APK versionCode strictly exceeds --prev-version-code (or previous git tag when --repo-dir is given).
  7. With --dual-mode-nemesis <pkg.zip>: asserts the companion adaptive NEMESIS package does NOT
     declare a hard `hmgapi` dependency and includes --gear-unknown-ok on `engine apply`.
"""

from __future__ import annotations

import argparse
import glob
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile


def find_aapt() -> str | None:
    for env_key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        root = os.environ.get(env_key)
        if root:
            hits = sorted(glob.glob(os.path.join(root, "build-tools", "*", "aapt")), reverse=True)
            if hits:
                return hits[0]
    for root in ("/opt/android-sdk", os.path.expanduser("~/Android")):
        hits = sorted(glob.glob(os.path.join(root, "build-tools", "*", "aapt")), reverse=True)
        if hits:
            return hits[0]
    return shutil.which("aapt")


def find_engine_jar(explicit: str | None) -> str | None:
    if explicit and os.path.isfile(explicit):
        return explicit
    sdk = os.environ.get("HMGAPI_SDK")
    if sdk:
        cand = os.path.join(sdk, "lib", "hmgapi-engine.jar")
        if os.path.isfile(cand):
            return cand
    here = os.path.dirname(os.path.abspath(__file__))
    for rel in (
        "../../HMG-API/out/sdk/lib/hmgapi-engine.jar",
        "../../HMG-API/out/engine-host",
    ):
        cand = os.path.abspath(os.path.join(here, rel))
        if os.path.exists(cand):
            return cand
    return None


def prev_version_code_from_git(repo_dir: str) -> tuple[str, int] | None:
    try:
        tags = subprocess.check_output(
            ["git", "-C", repo_dir, "tag", "--sort=-v:refname"],
            stderr=subprocess.DEVNULL,
            text=True,
        ).splitlines()
    except Exception:
        return None
    for tag in tags:
        tag = tag.strip()
        if not tag:
            continue
        for manifest_rel in subprocess.check_output(
            ["git", "-C", repo_dir, "ls-tree", "-r", "--name-only", tag],
            stderr=subprocess.DEVNULL,
            text=True,
        ).splitlines():
            if manifest_rel.endswith("AndroidManifest.xml"):
                try:
                    content = subprocess.check_output(
                        ["git", "-C", repo_dir, "show", f"{tag}:{manifest_rel}"],
                        stderr=subprocess.DEVNULL,
                        text=True,
                    )
                except Exception:
                    continue
                m = re.search(r'android:versionCode="(\d+)"', content)
                if m:
                    return tag, int(m.group(1))
    return None


def parse_apk_badging(aapt: str, apk_path: str) -> tuple[str, int] | None:
    out = subprocess.check_output([aapt, "dump", "badging", apk_path], stderr=subprocess.STDOUT, text=True)
    m_code = re.search(r"versionCode='(\d+)'", out)
    m_name = re.search(r"versionName='([^']*)'", out)
    if not m_code or not m_name:
        return None
    return m_name.group(1), int(m_code.group(1))


def main() -> int:
    ap = argparse.ArgumentParser(description="Pre-release verification gate for signed HMG-API mod archives.")
    ap.add_argument("mod_zip", help="Path to signed *.hmgapi.zip")
    ap.add_argument("--expected-uuid", default="", help="Required META-HMGAPI author key UUID")
    ap.add_argument("--expected-id", default="", help="Required mod.json id")
    ap.add_argument("--engine-jar", default="", help="Path to hmgapi-engine.jar (or engine-host dir)")
    ap.add_argument("--repo-dir", default="", help="Git repo directory for previous-tag versionCode comparison")
    ap.add_argument("--prev-version-code", type=int, default=None, help="Explicit previous APK versionCode")
    ap.add_argument("--allow-same-version-code", action="store_true", help="Do not fail if versionCode equals previous")
    ap.add_argument("--allow-legacy-name", action="store_true", help="Allow .zip filename without .hmgapi.zip suffix")
    ap.add_argument("--dual-mode-nemesis", default="", help="Companion adaptive *-nemesis-package.zip to verify")
    args = ap.parse_args()

    errors: list[str] = []
    warnings: list[str] = []
    zip_path = os.path.abspath(args.mod_zip)
    base = os.path.basename(zip_path)

    if not os.path.isfile(zip_path):
        print(f"FAIL: file not found: {zip_path}", file=sys.stderr)
        return 1

    if not args.allow_legacy_name and not base.endswith(".hmgapi.zip"):
        errors.append(f"filename '{base}' must end with '.hmgapi.zip'")

    try:
        zf = zipfile.ZipFile(zip_path, "r")
    except zipfile.BadZipFile:
        print(f"FAIL: corrupt zip archive: {zip_path}", file=sys.stderr)
        return 1

    with zf:
        names = set(zf.namelist())
        for req in ("mod.json", "META-HMGAPI/manifest.json", "META-HMGAPI/signature"):
            if req not in names:
                errors.append(f"missing required entry '{req}'")
        if errors:
            for e in errors:
                print(f"FAIL: {e}", file=sys.stderr)
            return 1

        mod_meta = json.loads(zf.read("mod.json").decode("utf-8"))
        sig_meta = json.loads(zf.read("META-HMGAPI/manifest.json").decode("utf-8"))
        mod_id = str(mod_meta.get("id") or "")
        mod_ver = str(mod_meta.get("version") or "")
        uuid = str(sig_meta.get("uuid") or "")

        if args.expected_id and mod_id != args.expected_id:
            errors.append(f"mod.json id='{mod_id}' != expected '{args.expected_id}'")
        if args.expected_uuid and uuid != args.expected_uuid:
            errors.append(f"author UUID '{uuid}' != expected '{args.expected_uuid}'")
        if not mod_ver:
            errors.append("mod.json is missing 'version'")

        files_map = sig_meta.get("files") if isinstance(sig_meta.get("files"), dict) else {}
        if not files_map:
            errors.append("META-HMGAPI/manifest.json contains no 'files' entries")
        for rel, want_sha in files_map.items():
            if rel not in names:
                errors.append(f"manifest file '{rel}' missing from zip")
                continue
            got_sha = hashlib.sha256(zf.read(rel)).hexdigest()
            if got_sha.lower() != str(want_sha).lower():
                errors.append(f"SHA-256 mismatch for '{rel}': got {got_sha}, expected {want_sha}")

        with tempfile.TemporaryDirectory(prefix="hmgapi-verify-") as tmp:
            mod_dir = os.path.join(tmp, "mod")
            zf.extractall(mod_dir)

            engine_cp = find_engine_jar(args.engine_jar)
            java_bin = shutil.which("java")
            if engine_cp and java_bin:
                proc = subprocess.run(
                    [java_bin, "-cp", engine_cp, "hmgapi.engine.Signing", "verify", mod_dir],
                    capture_output=True,
                    text=True,
                )
                if proc.returncode != 0:
                    errors.append(
                        f"Signing verify failed (rc={proc.returncode}): {(proc.stdout + proc.stderr).strip()}"
                    )
            else:
                warnings.append("skipped cryptographic Signing verify (java or hmgapi-engine.jar unavailable)")

            apps = mod_meta.get("apps") if isinstance(mod_meta.get("apps"), list) else []
            aapt = find_aapt() if apps else None
            if apps and not aapt:
                warnings.append("skipped APK versionName/versionCode check (aapt not found)")
            for app in apps:
                apk_rel = app.get("apk") if isinstance(app, dict) else ""
                if not apk_rel:
                    continue
                apk_path = os.path.join(mod_dir, apk_rel)
                if not os.path.isfile(apk_path):
                    errors.append(f"declared APK '{apk_rel}' missing from zip")
                    continue
                if aapt:
                    parsed = parse_apk_badging(aapt, apk_path)
                    if not parsed:
                        errors.append(f"could not parse versionName/versionCode from {apk_rel}")
                        continue
                    vname, vcode = parsed
                    if vname != mod_ver:
                        errors.append(f"APK {apk_rel} versionName='{vname}' != mod.json version='{mod_ver}'")
                    prev_code = args.prev_version_code
                    prev_label = "previous"
                    if prev_code is None and args.repo_dir:
                        found = prev_version_code_from_git(args.repo_dir)
                        if found:
                            prev_tag, prev_code = found
                            prev_label = f"tag {prev_tag}"
                    if prev_code is not None:
                        if vcode < prev_code or (vcode == prev_code and not args.allow_same_version_code):
                            errors.append(
                                f"APK {apk_rel} versionCode={vcode} did not increase over {prev_label} ({prev_code})"
                            )
                    print(f"  APK {apk_rel}: versionName={vname}, versionCode={vcode}")

    if args.dual_mode_nemesis:
        nem_path = os.path.abspath(args.dual_mode_nemesis)
        if not os.path.isfile(nem_path):
            errors.append(f"dual-mode NEMESIS package not found: {nem_path}")
        else:
            with zipfile.ZipFile(nem_path, "r") as nz:
                if "NEMESIS.data" not in nz.namelist():
                    errors.append(f"{os.path.basename(nem_path)}: missing NEMESIS.data")
                else:
                    nd = nz.read("NEMESIS.data").decode("utf-8", errors="replace")
                    m_dep = re.search(r"(?m)^depends\s*=\s*(.*)$", nd)
                    if m_dep:
                        deps = [d.strip().strip('"').strip("'") for d in m_dep.group(1).split(",") if d.strip()]
                        for d in deps:
                            if d.startswith("hmgapi") and not d.startswith("!"):
                                errors.append(
                                    f"dual-mode NEMESIS package has hard hmgapi dependency '{d}' (breaks standalone)"
                                )
                if "scripts/postinstall.sh" in nz.namelist():
                    post = nz.read("scripts/postinstall.sh").decode("utf-8", errors="replace")
                    if "engine apply" in post and "--gear-unknown-ok" not in post:
                        errors.append(
                            f"{os.path.basename(nem_path)}: scripts/postinstall.sh calls 'engine apply' without --gear-unknown-ok"
                        )
                if "scripts/preuninstall.sh" in nz.namelist():
                    preu = nz.read("scripts/preuninstall.sh").decode("utf-8", errors="replace")
                    if "HMGAPI_NEMESIS_SYNC" not in preu:
                        warnings.append(
                            f"{os.path.basename(nem_path)}: scripts/preuninstall.sh missing HMGAPI_NEMESIS_SYNC guard"
                        )

    for w in warnings:
        print(f"WARN: {w}")
    if errors:
        for e in errors:
            print(f"FAIL: {e}", file=sys.stderr)
        return 1

    print(f"OK: {base} (id={mod_id}, version={mod_ver}, uuid={uuid}, files={len(files_map)})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
