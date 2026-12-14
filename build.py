#!/usr/bin/env python3
"""Manual build for SyncMusic: aapt2 -> kotlinc -> d8 (plain, NO R8) -> zipalign -> apksigner.
Reuses SDK/kotlinc/keystore from the PomEast workspace. No Gradle, no network."""
import glob, hashlib, os, re, shutil, subprocess, sys, zipfile

ROOT = os.path.expanduser("~/workspace/syncmusic")
POM = os.path.expanduser("~/workspace/pomeast-rebuild")
SDK = f"{POM}/sdk"
BT = f"{SDK}/build-tools/35.0.0"
AAPT2, D8, ZIPALIGN, APKSIGNER = f"{BT}/aapt2", f"{BT}/d8", f"{BT}/zipalign", f"{BT}/apksigner"
ANDROID_JAR = f"{SDK}/platforms/android-35/android.jar"
KOTLINC = f"{POM}/tools-manual/kotlinc/bin/kotlinc"
STDLIB = f"{POM}/deps/kotlin-stdlib-2.0.20.jar"
ZXING = f"{ROOT}/libs/zxing-core-3.5.3.jar"
JUNIT = f"{POM}/deps/junit-platform-console-standalone-1.10.2.jar"
KS = os.path.expanduser("~/workspace/apk-smooth/tools/smooth.keystore")
APP = f"{ROOT}/app/src/main"
BUILD = f"{ROOT}/build"
OUT = os.path.expanduser("~/workspace/your_files/SyncMusic-v42.apk")
OUT_COPY = os.path.expanduser("~/workspace/your_files/SyncMusic-MVP.apk")
JAVA_HOME = os.path.expanduser("~/workspace/tools/jdk/jdk-21.0.13.1+2")
ENV = dict(os.environ, JAVA_HOME=JAVA_HOME, PATH=f"{JAVA_HOME}/bin:" + os.environ["PATH"])

def run(cmd, **kw):
    print("+", " ".join(cmd)[:200], flush=True)
    r = subprocess.run(cmd, capture_output=True, text=True, env=ENV, **kw)
    if r.returncode != 0:
        print(r.stdout[-6000:]); print(r.stderr[-6000:], file=sys.stderr)
        raise SystemExit(f"FAILED {cmd[0]} rc={r.returncode}")
    return r

def main():
    stage = sys.argv[1] if len(sys.argv) > 1 else "all"
    os.makedirs(BUILD, exist_ok=True)

    if stage in ("all", "test"):
        tout = f"{BUILD}/test-classes"; shutil.rmtree(tout, ignore_errors=True); os.makedirs(tout)
        srcs = [f"{APP}/java/com/anowar/syncmusic/sync/ClockSync.kt",
                f"{APP}/java/com/anowar/syncmusic/sync/TimingBalance.kt",
                f"{APP}/java/com/anowar/syncmusic/data/Models.kt",
                f"{APP}/java/com/anowar/syncmusic/network/Protocol.kt",
                f"{APP}/java/com/anowar/syncmusic/ui/QrCode.kt",
                f"{APP}/java/com/anowar/syncmusic/ui/PageNav.kt",
                f"{APP}/java/com/anowar/syncmusic/ui/SystemInsets.kt",
                f"{APP}/java/com/anowar/syncmusic/player/Amplifier.kt"] + \
               glob.glob(f"{ROOT}/app/src/test/java/**/*.kt", recursive=True)
        run([KOTLINC, "-jvm-target", "17", "-classpath", f"{JUNIT}:{ANDROID_JAR}:{ZXING}", "-d", tout] + srcs)
        r = run(["java", "-jar", JUNIT, "execute", "--class-path", f"{tout}:{STDLIB}:{ANDROID_JAR}:{ZXING}",
                 "--scan-class-path", "--details", "summary"])
        print("\n".join(l for l in r.stdout.splitlines() if "tests" in l or "successful" in l or "failed" in l))

    if stage in ("all", "apk"):
        flat = f"{BUILD}/flat"; shutil.rmtree(flat, ignore_errors=True); os.makedirs(flat)
        run([AAPT2, "compile", "--dir", f"{APP}/res", "-o", flat])
        flats = sorted(glob.glob(f"{flat}/*.flat"))
        run([AAPT2, "link", "-o", f"{BUILD}/resources.apk", "-I", ANDROID_JAR,
             "--manifest", f"{APP}/AndroidManifest.xml",
             "--min-sdk-version", "26", "--target-sdk-version", "35",
             "--version-code", "8", "--version-name", "0.4.2"] + flats)

        classes = f"{BUILD}/classes"; shutil.rmtree(classes, ignore_errors=True); os.makedirs(classes)
        srcs = glob.glob(f"{APP}/java/**/*.kt", recursive=True)
        run([KOTLINC, "-J-Xmx1536m", "-jvm-target", "17",
             "-classpath", f"{ANDROID_JAR}:{STDLIB}:{ZXING}", "-d", classes] + srcs)
        print(f"compiled {len(srcs)} sources")

        appjar = f"{BUILD}/app-classes.jar"
        with zipfile.ZipFile(appjar, "w", zipfile.ZIP_DEFLATED) as z:
            for root, _, fnames in os.walk(classes):
                for fn in fnames:
                    p = os.path.join(root, fn)
                    z.write(p, os.path.relpath(p, classes))
        dexdir = f"{BUILD}/dex"; shutil.rmtree(dexdir, ignore_errors=True); os.makedirs(dexdir)
        run([D8, "--lib", ANDROID_JAR, "--min-api", "26", "--output", dexdir, appjar, STDLIB, ZXING])
        print("dex:", sorted(os.listdir(dexdir)))

        unsigned = f"{BUILD}/unsigned.apk"
        shutil.copy(f"{BUILD}/resources.apk", unsigned)
        with zipfile.ZipFile(unsigned, "a", zipfile.ZIP_DEFLATED) as z:
            for d in sorted(glob.glob(f"{dexdir}/*.dex")):
                z.write(d, os.path.basename(d))
        aligned = f"{BUILD}/aligned.apk"
        run([ZIPALIGN, "-f", "-p", "4", unsigned, aligned])

        info = open(os.path.expanduser("~/workspace/apk-smooth/tools/keystore-info.txt")).read()
        pw = re.search(r"(?:password|pass)\s*[:=]\s*(\S+)", info, re.I).group(1)
        env = dict(ENV, SYNCMUSIC_KS_PASS=pw)
        r = subprocess.run([APKSIGNER, "sign", "--ks", KS, "--ks-key-alias", "pomeast-smooth",
                            "--ks-pass", "env:SYNCMUSIC_KS_PASS", "--key-pass", "env:SYNCMUSIC_KS_PASS",
                            "--v1-signing-enabled", "true", "--v2-signing-enabled", "true",
                            "--v3-signing-enabled", "true", "--out", OUT, aligned],
                           capture_output=True, text=True, env=env)
        if r.returncode != 0:
            print(r.stdout[-3000:]); print(r.stderr[-3000:], file=sys.stderr)
            raise SystemExit("signing failed")
        run([APKSIGNER, "verify", "--verbose", OUT])
        badging = run([AAPT2, "dump", "badging", OUT])
        print("\n".join(badging.stdout.splitlines()[:4]))
        shutil.copy(OUT, OUT_COPY)
        data = open(OUT, "rb").read()
        print(f"APK: {OUT}\nsize: {len(data)} bytes\nsha256: {hashlib.sha256(data).hexdigest()}")

if __name__ == "__main__":
    main()
