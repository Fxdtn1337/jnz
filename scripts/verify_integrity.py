"""Offline regression of the published JAR check and actual JNI loading."""
import argparse
import datetime
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import time
import zipfile

ROOT = Path(__file__).resolve().parents[1]
OPTIONS = ["-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8"]


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def exercise(folder, compiler, runtimes, steps):
    def run(name, command, error=None):
        print(name, flush=True)
        started = time.monotonic()
        proc = subprocess.run(command, cwd=ROOT, capture_output=True, timeout=600)
        output = (proc.stdout + proc.stderr).decode("utf-8", "replace")
        (folder / (name + ".log")).write_text(output, encoding="utf-8")
        steps.append(dict(name=name, exit=proc.returncode, seconds=round(time.monotonic() - started, 3)))
        if (proc.returncode == 0) != (error is None) or (error and error not in output):
            raise AssertionError(f"{name} expected {error or 'success'}\n{output}")
        return proc.stdout.strip()

    java = runtimes[0]
    javac = java.with_name("javac" + java.suffix)
    cli = [java, *OPTIONS, "-jar", compiler]
    run("compile-readback", [javac, "-encoding", "UTF-8", "-source", "8", "-target", "8", "-cp", compiler,
                             "-d", folder, ROOT / "scripts/ModuleReadbackProbe.java"])
    for i, runtime in enumerate(runtimes):
        run(f"readback-{i}", [runtime, *OPTIONS, "-Xverify:all", "-cp", os.pathsep.join(map(str, [folder, compiler])),
                              "dev.jnz.runtime.ModuleReadbackProbe"])
    source = folder / "Probe.java"
    source.write_text("public class Probe { static int twice(int n) { return n * 2; } "
                      "public static void main(String[] args) { System.out.println(twice(21)); } }")
    run("compile", [javac, "-source", "8", "-target", "8", source])
    original = folder / "input.jar"
    with zipfile.ZipFile(original, "w") as out:
        out.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nMain-Class: Probe\r\n\r\n")
        out.write(folder / "Probe.class", "Probe.class")
    run("reject-ordinary-jar", [*cli, "verify", "--input", original, "--sha256", digest(original)],
        "未找到 J2Rust")
    for mode in ("direct", "external", "embedded"):
        jar = folder / (mode + ".jar")
        run("build-" + mode, [*cli, "build", "--input", original, "--output", jar, "--native-output", mode,
                              "--include", "Probe#twice", "--strict", "--pre-obfuscation", "off",
                              "--shard-size", "4K", "--loader-codec", "deflate"])
        expected = digest(jar)
        check = [*cli, "verify", "--input", jar, "--sha256", expected.upper()]
        run(mode + "-verify", check)
        run(mode + "-bad-hash", [*check[:-1], "0" * 64], "JAR SHA-256 校验失败")
        run(mode + "-missing-hash", check[:-2], "--sha256")
        if digest(jar) != expected:
            raise AssertionError("verification changed the delivery")
        for i, runtime in enumerate(runtimes):
            if run(f"{mode}-jni-{i}", [runtime, *OPTIONS, "-Xverify:all", "-jar", jar]) != b"42":
                raise AssertionError("incorrect JNI output")
        launch = [java, *OPTIONS, "-Xverify:all", "-jar", jar]
        if mode == "direct":
            report = json.loads((folder / "direct.jar.reports/frontend-skips.json").read_text(encoding="utf-8"))
            assert report["nativeOutput"] == "direct" and not report["externalLibraries"]
            assert not Path(str(jar) + ".native").exists()
            with zipfile.ZipFile(jar) as archive:
                libraries = [n for n in archive.namelist() if n.endswith((".dll", ".so", ".dylib"))]
                assert libraries == report["directLibraries"] and len(libraries) == 1
                assert not any(n.endswith(".part") for n in archive.namelist())
                entry = archive.getinfo(libraries[0])
                assert entry.compress_type == zipfile.ZIP_STORED and not entry.flag_bits & 1
                image = archive.read(entry)
                compiled = list(Path(str(jar) + ".build").rglob("jnzr_*" + Path(entry.filename).suffix))
                assert len(compiled) == 1 and compiled[0].read_bytes() == image
                changed = folder / "changed-direct.jar"
                with zipfile.ZipFile(changed, "w") as damaged:
                    for item in archive.infolist():
                        content = archive.read(item)
                        if item.filename == entry.filename:
                            content = content[:-1] + bytes([content[-1] ^ 1])
                        damaged.writestr(item, content)
            run("direct-change-verify", [*cli, "verify", "--input", changed, "--sha256", digest(changed)],
                "内置动态库 SHA-256")
            run("direct-change-launch", [*launch[:-1], changed], "内置动态库 SHA-256")
        elif mode == "external":
            files = list(Path(str(jar) + ".native").glob("*/*"))
            if len(files) != 1:
                raise AssertionError("expected one native file")
            library = files[0]
            raw = library.read_bytes()
            try:
                for name, new, reason in [("substitution", raw[:-1] + bytes([raw[-1] ^ 1]), "SHA-256"),
                                          ("truncated", raw[:-1], "长度校验失败"),
                                          ("missing", None, "找不到外置动态库")]:
                    if new is None:
                        library.unlink()
                    else:
                        library.write_bytes(new)
                    run(name + "-verify", check, reason)
                    run(name + "-launch", launch, reason)
            finally:
                library.write_bytes(raw)
            run("restored", check)
        else:
            with zipfile.ZipFile(jar) as archive:
                entries = {key: archive.read(key) for key in archive.namelist()}
            parts = [key for key in entries if key.endswith(".part")]
            if len(parts) < 2:
                raise AssertionError("fixture should span multiple parts")
            for name, key, offset, error in [
                ("catalog", next(k for k in entries if k.endswith("/catalog.bin")), -1, "模块目录 SHA-256"),
                ("index", next(k for k in entries if k.endswith("/index.bin")), -1, "模块元数据 SHA-256"),
                ("frame", parts[-1], 17, "模块分片 SHA-256")]:
                damaged = folder / (name + ".jar")
                changed = bytearray(entries[key])
                changed[offset] ^= 1
                with zipfile.ZipFile(damaged, "w") as out:
                    for entry, data in entries.items():
                        out.writestr(entry, changed if entry == key else data)
                run(name + "-verify", [*cli, "verify", "--input", damaged, "--sha256", expected],
                    "JAR SHA-256 校验失败")
                # 仅测试时用样本自身的摘要隔离内层检查，实际验包仍须独立发布摘要。
                if name == "frame":
                    run("embedded-frame-content", [*cli, "verify", "--input", damaged,
                                                   "--sha256", digest(damaged)], error)
                run(name + "-launch", [*launch[:-1], damaged], error)
            missing = folder / "missing-frame.jar"
            with zipfile.ZipFile(missing, "w") as out:
                for entry, data in entries.items():
                    if entry != parts[0]:
                        out.writestr(entry, data)
            run("embedded-missing-frame", [*cli, "verify", "--input", missing,
                                           "--sha256", digest(missing)], "缺少模块资源 " + parts[0])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compiler", type=Path, default=ROOT / "out/j2rust.jar")
    parser.add_argument("--java", type=Path, action="append", default=[], help="additional JVM")
    args = parser.parse_args()
    jvms = [Path(shutil.which("java")).resolve(), *args.java]
    root = ROOT / "out/verification/integrity" / datetime.datetime.now().strftime("run-%Y%m%d-%H%M%S-%f")
    root.mkdir(parents=True)
    report = dict(status="failed", compiler=digest(args.compiler), jvms=list(map(str, jvms)), steps=[])
    try:
        exercise(root, args.compiler.resolve(), jvms, report["steps"])
        if digest(args.compiler) != report["compiler"]:
            raise AssertionError("compiler changed during verification")
        report["status"] = "passed"
    finally:
        (root / "results.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
        print(report["status"], root)
