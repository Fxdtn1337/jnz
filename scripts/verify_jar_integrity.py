"""Offline launch, packaging and mutation tests for J2Rust --integrity jar."""
import argparse
import datetime
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import warnings
import zipfile

ROOT = Path(__file__).resolve().parents[1]
UTF8 = ["-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8"]


def exercise(folder, compiler, jvms, steps):
    def run(name, cmd, expected=None, output=None):
        print(name, flush=True)
        proc = subprocess.run(cmd, cwd=ROOT, capture_output=True, timeout=600)
        log = (proc.stdout + proc.stderr).decode("utf-8", "replace")
        (folder / (name + ".log")).write_text(log, encoding="utf-8")
        steps.append(dict(name=name, exit=proc.returncode, expected=expected))
        if expected is not None:
            if proc.returncode == 0 or expected not in log or b"RESULT=" in proc.stdout:
                raise AssertionError(name + " did not reject as expected\n" + log)
        elif proc.returncode or (output is not None and proc.stdout.strip() != output):
            raise AssertionError(name + " failed\n" + log)

    def pack(path, records, compression=zipfile.ZIP_STORED):
        with warnings.catch_warnings(), zipfile.ZipFile(path, "w", compression) as out:
            warnings.filterwarnings("ignore", message="Duplicate name:")
            for name, data in records:
                out.writestr(name, data)

    java = jvms[0]
    javac = java.with_name("javac" + java.suffix)
    src = folder / "Probe.java"
    src.write_text('public class Probe { static int twice(int x) { return 2*x; } '
                   'public static void main(String[] args) { System.out.println("RESULT=" + twice(21)); } }'
                   'class Unused { static String text() { return "original"; } }', encoding="utf-8")
    run("compile", [javac, "-source", "8", "-target", "8", src])
    original = folder / "input.jar"
    manifest = "META-INF/MANIFEST.MF"
    resource = "data/说明.txt"
    pack(original, [(manifest, b"Manifest-Version: 1.0\r\nMain-Class: Probe\r\n\r\n"),
                    ("Probe.class", (folder / "Probe.class").read_bytes()),
                    ("Unused.class", (folder / "Unused.class").read_bytes()),
                    ("data/", b""), (resource, b"hello"), ("empty", b"")])
    cli = [java, *UTF8, "-jar", compiler, "build", "--input", original, "--include", "Probe#twice",
           "--strict", "--pre-obfuscation", "off"]
    run("invalid-option", [*cli, "--integrity", "unknown"], "integrity 需要")
    config = folder / "build.properties"
    config.write_text("integrity=jar\n", encoding="utf-8")
    for mode in ("embedded", "external"):
        jar = folder / (mode + ".jar")
        report = folder / (mode + ".json")
        opt = ["--integrity", "jar"] if mode == "embedded" else ["--config", config]
        run(mode + "-build", [*cli, "--native-output", mode, "--output", jar, "--report", report, *opt])
        if json.loads(report.read_text(encoding="utf-8"))["integrity"] != "jar":
            raise AssertionError("missing integrity mode")
        with zipfile.ZipFile(jar) as archive:
            entries = {key: archive.read(key) for key in archive.namelist()}
        for key, data in entries.items():
            if key.startswith("dev/jnz/runtime/") and any(marker in data for marker in (
                    b"JN3_JAR_RECORD", b"JarIntegrity", b"verifyOnce", b"jarRecord")):
                raise AssertionError("unprocessed runtime template " + key)
        for i, runtime in enumerate(jvms):
            run(f"{mode}-launch-{i}", [runtime, *UTF8, "-Xverify:all", "-jar", jar], output=b"RESULT=42")
        if mode == "external":
            # No corresponding .native directory. JAR validation must fail first.
            bad = folder / "changed-external.jar"
            pack(bad, {**entries, resource: b"HELLO"}.items())
            run("external-order", [java, *UTF8, "-jar", bad], "JAR 完整性校验失败")
            continue

        reordered = folder / "repacked.jar"
        pack(reordered, reversed(list(entries.items())), zipfile.ZIP_DEFLATED)
        run("repacked", [java, *UTF8, "-Xverify:all", "-jar", reordered], output=b"RESULT=42")
        unused = entries["Unused.class"].replace(b"original", b"modified")
        if unused == entries["Unused.class"]:
            raise AssertionError("missing unused class fixture")
        changes = {
            "resource": {resource: b"HELLO"},
            "class": {"Unused.class": unused},
            "manifest": {manifest: entries[manifest].replace(b"1.0", b"1.1")},
            "extra": {"added.txt": b""},
            "removed": {"empty": None},
            "renamed": {"empty": None, "other": b""},
            "duplicate": {"empty": None},
        }
        for label, patch in changes.items():
            changed = [(k, v) for k, v in {**entries, **patch}.items() if v is not None]
            if label == "duplicate":
                changed.append((resource, b"hello"))
            bad = folder / (label + ".jar")
            pack(bad, changed)
            reason = "重复条目" if label == "duplicate" else "JAR 完整性校验失败"
            for i, runtime in enumerate(jvms):
                run(f"{label}-{i}", [runtime, *UTF8, "-Xverify:all", "-jar", bad], reason)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compiler", type=Path, default=ROOT / "out/j2rust.jar")
    parser.add_argument("--java", type=Path, action="append", default=[], help="additional JVM")
    args = parser.parse_args()
    jvms = [Path(shutil.which("java")).resolve(), *args.java]
    folder = ROOT / "out/verification/jar-integrity" / datetime.datetime.now().strftime("run-%Y%m%d-%H%M%S-%f")
    folder.mkdir(parents=True)
    report = dict(status="failed", compiler=hashlib.sha256(args.compiler.read_bytes()).hexdigest(),
                  jvms=list(map(str, jvms)), steps=[])
    try:
        exercise(folder, args.compiler.resolve(), jvms, report["steps"])
        if hashlib.sha256(args.compiler.read_bytes()).hexdigest() != report["compiler"]:
            raise AssertionError("compiler changed during verification")
        report["status"] = "passed"
    finally:
        (folder / "results.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
        print(report["status"], folder)
