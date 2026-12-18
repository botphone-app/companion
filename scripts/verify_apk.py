#!/usr/bin/env python3
"""Check that a signed Companion APK is the CI-built APK plus a signature, and nothing else.

    scripts/verify_apk.py SIGNED.apk UNSIGNED.apk [--cert-sha256 HEX]
    scripts/verify_apk.py --unsigned A.apk B.apk      # two unsigned builds: only the contents are compared

SIGNED.apk is the published, project-signed release. UNSIGNED.apk is the APK the public CI built from the tagged commit
(a GitHub Release asset with a build attestation) or one you built yourself with `./gradlew assembleRelease`.
Compares every file inside the two APKs except META-INF/ (where signatures live) by name and SHA-256, and, when
apksigner is on PATH (Android SDK build-tools), prints the signing certificate and checks it against signing-cert.sha256.
With --unsigned both files are unsigned builds (for example your own rebuild against the CI one): only the contents are
compared and no signature or certificate is checked. Exit 0 only when all checks pass.
"""
import hashlib
import os
import re
import shutil
import subprocess
import sys
import zipfile


def entries(path):
    out = {}
    with zipfile.ZipFile(path) as z:
        for i in z.infolist():
            if i.filename.startswith("META-INF/") or i.is_dir():
                continue
            out[i.filename] = hashlib.sha256(z.read(i)).hexdigest()
    return out


def cert_sha256(apk):
    tool = shutil.which("apksigner")
    if not tool:
        return None
    r = subprocess.run([tool, "verify", "--print-certs", apk], capture_output=True, text=True)
    if r.returncode != 0:
        sys.exit("apksigner does not accept the signature:\n" + r.stdout + r.stderr)
    m = re.search(r"certificate SHA-256 digest: ([0-9a-f]{64})", r.stdout)
    return m.group(1) if m else None


def main(argv):
    unsigned_mode = "--unsigned" in argv
    argv = [a for a in argv if a != "--unsigned"]
    args = [a for a in argv if not a.startswith("--")]
    want = None
    if "--cert-sha256" in argv:
        want = argv[argv.index("--cert-sha256") + 1].lower()
        args.remove(want if want in args else argv[argv.index("--cert-sha256") + 1])
    if len(args) != 2:
        sys.exit(__doc__)
    signed, unsigned = args
    root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    if want is None and not unsigned_mode:
        want = open(os.path.join(root, "signing-cert.sha256")).read().strip().lower()
    ok = True
    a, b = entries(signed), entries(unsigned)
    for name in sorted(set(a) | set(b)):
        if a.get(name) != b.get(name):
            ok = False
            print("DIFFERS  %s  (%s)" % (name, "only in signed" if name not in b else "only in unsigned" if name not in a else "content"))
    print("files compared (outside META-INF): %d, differing: %d" % (len(set(a) | set(b)), sum(a.get(n) != b.get(n) for n in set(a) | set(b))))
    got = None if unsigned_mode else cert_sha256(signed)
    if unsigned_mode:
        pass
    elif got is None:
        print("apksigner not found: certificate not checked (install Android SDK build-tools)")
    else:
        print("signing certificate SHA-256: " + got)
        if got != want:
            ok = False
            print("CERTIFICATE MISMATCH: expected " + want)
    if unsigned_mode:
        print("OK: the two APKs have identical contents (no signature checked)" if ok else "FAILED")
    else:
        print("OK: the signed APK is the CI build plus the project's signature" if ok else "FAILED")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
