"""Build and inspect an actual multidex APK through bytecode and Android native pipelines."""
import argparse
import datetime
import hashlib
import json
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import time
import zipfile
import zlib

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT / "out/tools/android"


def manifest(api=26):
    strings = ["android", "http://schemas.android.com/apk/res/android", "manifest", "package", "dev.jnz.apkprobe",
               "uses-sdk", "minSdkVersion", "targetSdkVersion", "application", "debuggable", "hasCode", "extractNativeLibs"]
    offsets, data = [], b""
    for text in strings:
        raw = text.encode()
        offsets.append(len(data))
        data += bytes([len(text), len(raw)]) + raw + b"\0"
    data += b"\0" * (-len(data) % 4)
    pool = struct.pack("<HHIIIIII", 1, 28, 28 + len(offsets) * 4 + len(data), len(strings), 0, 256,
                       28 + len(offsets) * 4, 0) + struct.pack("<" + "I" * len(offsets), *offsets) + data
    ids = [0] * len(strings)
    for index, resource in [(6, 0x0101020c), (7, 0x01010270), (9, 0x0101000f), (10, 0x0101000c), (11, 0x010104ea)]:
        ids[index] = resource
    resource_map = struct.pack("<HHI", 0x180, 8, 8 + 4 * len(ids)) + struct.pack("<" + "I" * len(ids), *ids)
    def node(kind, payload):
        return struct.pack("<HHIII", kind, 16, 16 + len(payload), 1, 0xffffffff) + payload
    def attribute(name, value, kind=16, ns=1):
        return struct.pack("<IIIHBBI", ns, strings.index(name), value if kind == 3 else 0xffffffff, 8, 0, kind, value)
    def start(name, attrs):
        return node(0x102, struct.pack("<IIHHHHHH", 0xffffffff, strings.index(name), 20, 20, len(attrs), 0, 0, 0) + b"".join(attrs))
    def end(name):
        return node(0x103, struct.pack("<II", 0xffffffff, strings.index(name)))
    body = pool + resource_map + node(0x100, struct.pack("<II", 0, 1))
    body += start("manifest", [attribute("package", 4, 3, 0xffffffff)])
    body += start("uses-sdk", [attribute("minSdkVersion", api), attribute("targetSdkVersion", max(api, 28))]) + end("uses-sdk")
    body += start("application", [attribute("debuggable", 1, 18), attribute("hasCode", 1, 18), attribute("extractNativeLibs", 1, 18)]) + end("application")
    body += end("manifest") + node(0x101, struct.pack("<II", 0, 1))
    return struct.pack("<HHI", 3, 8, len(body) + 8) + body


def elf(data):
    assert data[:4] == b"\x7fELF" and data[5] == 1
    width = data[4]
    machine = struct.unpack_from("<H", data, 18)[0]
    if width == 2:
        offset, size, count = struct.unpack_from("<Q", data, 32)[0], struct.unpack_from("<H", data, 54)[0], struct.unpack_from("<H", data, 56)[0]
        segments = [struct.unpack_from("<IIQQQQQQ", data, offset + i * size) for i in range(count)]
        load = [(s[2], s[3], s[7]) for s in segments if s[0] == 1]
    else:
        offset, size, count = struct.unpack_from("<I", data, 28)[0], struct.unpack_from("<H", data, 42)[0], struct.unpack_from("<H", data, 44)[0]
        segments = [struct.unpack_from("<8I", data, offset + i * size) for i in range(count)]
        load = [(s[1], s[2], s[7]) for s in segments if s[0] == 1]
    assert load and all(align >= 16384 and (off - addr) % 16384 == 0 for off, addr, align in load), "ELF lacks 16 KB alignment"
    return {"bits": 64 if width == 2 else 32, "machine": machine, "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--compiler", type=Path, default=ROOT / "out/j2rust.jar")
    p.add_argument("--java", default=shutil.which("java"))
    p.add_argument("--android-java", default="C:/Program Files/Java/jdk-17/bin/java.exe")
    p.add_argument("--ndk", type=Path, default=TOOLS / "ndk")
    args = p.parse_args()
    out = ROOT / "out/verification/apk" / datetime.datetime.now().strftime("run-%Y%m%d-%H%M%S")
    out.mkdir(parents=True)
    compiler = out / "compiler.jar"
    shutil.copyfile(args.compiler, compiler)
    facts = {"deviceExecutionVerified": False, "steps": []}
    def run(label, command, success=True):
        print(label, flush=True)
        start = time.monotonic()
        process = subprocess.run([str(x) for x in command], cwd=ROOT, capture_output=True, timeout=900)
        (out / (label + ".log")).write_bytes(process.stdout + process.stderr)
        facts["steps"].append({"name": label, "exit": process.returncode, "seconds": round(time.monotonic() - start, 2)})
        assert (process.returncode == 0) == success, (label, process.returncode, (process.stdout + process.stderr).decode("utf-8", "replace")[-5000:])
        return process.stdout
    cli = [args.java, "-Dfile.encoding=UTF-8", "-jar", compiler, "build"]
    d8 = [args.android_java, "-cp", TOOLS / "r8.jar", "com.android.tools.r8.D8", "--release", "--min-api", "26"]
    d2j = [args.android_java, "-cp", str(TOOLS / "dex-tools/lib/*"), "com.googlecode.dex2jar.tools.Dex2jarCmd", "--force"]
    try:
        classes = out / "classes"
        classes.mkdir()
        source = out / "Probe.java"
        source.write_text('''package apk;
public class Probe {
 private static int count=7;
 public static int calc(int n) { return (n*37+11)^count; }
 public static long wide(long n) { return n*29L-7; }
 public static double real(double n) { return n*1.5+0.25; }
 public static String text(String s) { return "apk-secret"+s+Other.value(); }
 public static int except(int n) { try { return 91/n; } catch (ArithmeticException e) {return -5;} }
 public static void main(String[] a) { System.out.println(calc(123)+":"+wide(1234567890L)+":"+real(0.75)+":"+text("x")+":"+except(0)); }
}''', encoding="utf-8")
        other = out / "Other.java"
        other.write_text('package apk; public class Other { public static int value() { return 31; } }', encoding="utf-8")
        javac = Path(args.java).with_name("javac.exe" if sys.platform == "win32" else "javac")
        run("javac", [javac, "-source", "8", "-target", "8", "-d", classes, source, other])
        expected = run("baseline", [args.java, "-Xverify:all", "-cp", classes, "apk.Probe"])
        dexes = []
        for n, name in enumerate(("Probe", "Other")):
            dest = out / ("dex-" + name)
            dest.mkdir()
            run("d8-" + name, [*d8, "--output", dest, classes / ("apk/" + name + ".class")])
            dexes.append(("classes.dex" if n == 0 else "classes2.dex", (dest / "classes.dex").read_bytes()))
        resource_entries = {}
        if (TOOLS / "aapt2.exe").exists() and (TOOLS / "android.jar").exists():
            res = out / "res"
            (res / "raw").mkdir(parents=True)
            (res / "values").mkdir()
            (res / "xml").mkdir()
            (res / "raw/payload.bin").write_bytes(b"resource-raw-payload\0\xff")
            (res / "values/strings.xml").write_text('<resources><string name="message">Original resource text</string></resources>', encoding="utf-8")
            (res / "xml/options.xml").write_text('<options message="@string/message"/>', encoding="utf-8")
            xml = out / "AndroidManifest.xml"
            xml.write_text('<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.jnz.apkprobe">'
                '<uses-sdk android:minSdkVersion="26" android:targetSdkVersion="28"/>'
                '<application android:debuggable="true" android:hasCode="true"/></manifest>', encoding="utf-8")
            flat = out / "resources.zip"
            linked = out / "resources.apk"
            run("aapt-compile", [TOOLS / "aapt2.exe", "compile", "--dir", res, "-o", flat])
            run("aapt-link", [TOOLS / "aapt2.exe", "link", "-o", linked, "--manifest", xml, "-I", TOOLS / "android.jar", flat])
            with zipfile.ZipFile(linked) as zip: resource_entries = {name:zip.read(name) for name in zip.namelist()}
        fixture = out / "input.apk"
        resource = b"unchanged-resource-content\0\xff"
        with zipfile.ZipFile(fixture, "w", zipfile.ZIP_DEFLATED) as zip:
            if not resource_entries: resource_entries["AndroidManifest.xml"] = manifest()
            for name, data in resource_entries.items(): zip.writestr(name, data)
            zip.writestr("assets/payload.bin", resource)
            for name, data in dexes: zip.writestr(name, data)
        reports = {}
        for mode in ("bytecode", "both", "native"):
            output, report = out / (mode + ".apk"), out / (mode + ".json")
            run("build-" + mode, [*cli, "--input", fixture, "--output", output, "--report", report,
                "--apk-mode", mode, "--android-ndk", args.ndk, "--vm-coverage", "partial", "--vm-include", "apk/Probe#except"])
            obj = json.loads(report.read_text(encoding="utf-8"))
            if mode != "bytecode":
                run("verify-modules-" + mode, [*cli[:-1], "verify", "--input", output, "--sha256", hashlib.sha256(output.read_bytes()).hexdigest()])
            assert obj["signature"] == "debug-verified" and obj["inputDex"] == 2
            assert set(obj["targets"]) == {"aarch64-linux-android", "arm-linux-androideabi", "x86_64-linux-android", "x86-linux-android"}
            with zipfile.ZipFile(output) as zip:
                assert zip.read("AndroidManifest.xml")[:4] == manifest()[:4] and zip.read("assets/payload.bin") == resource
                assert all(not name.endswith(".class") for name in zip.namelist())
                protection = obj["androidProtection"]
                assert protection["signatureCheck"] and len(protection["certificateSha256"]) == 64
                if "resources.arsc" in resource_entries:
                    assert protection["resourcePathsRenamed"] == 2
                    for old, new in protection["resourceMapping"].items():
                        assert old not in zip.namelist() and new in zip.namelist()
                        assert zip.read(new) == resource_entries[old]
                        assert old.encode() not in zip.read("resources.arsc")
                    run("aapt-dump-" + mode, [TOOLS / "aapt2.exe", "dump", "resources", output])
                    run("aapt-manifest-" + mode, [TOOLS / "aapt2.exe", "dump", "xmltree", output, "--file", "AndroidManifest.xml"])
                so = {name: zip.read(name) for name in zip.namelist() if name.startswith("assets/") and name.endswith(".so")}
                if mode == "bytecode":
                    assert not so
                    extracted = out / "bytecode.dex"
                    extracted.write_bytes(zip.read("classes.dex"))
                    jar = out / "bytecode-roundtrip.jar"
                    run("roundtrip-dex2jar", [*d2j, "-o", jar, extracted])
                    run("compile-frame-check", [javac, "-encoding", "UTF-8", "-cp", ROOT / "libs/asm-9.10.1.jar", "-d", out, ROOT / "scripts/ApkRoundtripFrames.java"])
                    framed = out / "bytecode-framed.jar"
                    sep = ";" if sys.platform == "win32" else ":"
                    run("recompute-jvm-frames", [args.java, "-cp", str(out) + sep + str(ROOT / "libs/asm-9.10.1.jar"), "ApkRoundtripFrames", jar, framed])
                    got = run("bytecode-execute", [args.java, "-Xverify:all", "-cp", framed, "apk.Probe"])
                    assert got == expected, (got, expected)
                else:
                    assert len(so) == 4
                    images = {}
                    for name, data in so.items():
                        target = next(t for t in obj["targets"] if t in name)
                        images[target] = elf(data)
                        assert b"Java_" in data
                        abi = {"aarch64-linux-android":"arm64-v8a", "arm-linux-androideabi":"armeabi-v7a", "x86_64-linux-android":"x86_64", "x86-linux-android":"x86"}[target]
                        lib = "lib/" + abi + "/libjnz_" + hashlib.sha256(data).hexdigest()[:20] + ".so"
                        assert zip.read(lib) == data
                        record = zip.getinfo(lib)
                        assert record.compress_type == zipfile.ZIP_STORED
                        raw = output.read_bytes()
                        namesize, extra = struct.unpack_from("<HH", raw, record.header_offset + 26)
                        assert (record.header_offset + 30 + namesize + extra) % 16384 == 0
                    assert {(v["machine"], v["bits"]) for v in images.values()} == {(183,64),(40,32),(62,64),(3,32)}
                    obj["images"] = images
            reports[mode] = obj
        # Existing native libraries narrow auto ABI selection and remain byte-identical.
        arm = next(v for k,v in so.items() if "aarch64-linux-android" in k)
        narrowed = out / "arm64-input.apk"
        with zipfile.ZipFile(fixture) as source, zipfile.ZipFile(narrowed, "w", zipfile.ZIP_DEFLATED) as zip:
            for name in source.namelist(): zip.writestr(name, source.read(name))
            zip.writestr("lib/arm64-v8a/libexisting.so", arm)
        narrowout, report = out / "arm64-output.apk", out / "arm64.json"
        run("auto-abi", [*cli, "--input", narrowed, "--output", narrowout, "--report", report,
                          "--android-ndk", args.ndk, "--apk-sign", "unsigned", "--apk-signature-check", "off"])
        assert json.loads(report.read_text())["targets"] == ["aarch64-linux-android"]
        with zipfile.ZipFile(narrowout) as zip: assert zip.read("lib/arm64-v8a/libexisting.so") == arm
        run("reject-host-target", [*cli, "--input", fixture, "--output", out / "invalid.apk", "--targets", "x86_64-windows-gnu"], False)
        assert not (out / "invalid.apk").exists()
        run("reject-unsigned-without-cert", [*cli, "--input", fixture, "--output", out / "unsigned-without-cert.apk", "--apk-sign", "unsigned", "--apk-mode", "bytecode"], False)
        assert not (out / "unsigned-without-cert.apk").exists()
        run("inspect-apk", [*cli[:-1], "inspect", "--input", fixture, "--report", out / "inspect.json"])
        assert json.loads((out / "inspect.json").read_text())["format"] == "apk"
        facts.update(status="passed", modes=reports, abiAutoDetection=True, resourcePreservation=True, bytecodeRoundtripExecution=True)
    except Exception:
        facts["status"] = "failed"
        raise
    finally:
        (out / "results.json").write_text(json.dumps(facts, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(out, flush=True)


if __name__ == "__main__":
    main()
