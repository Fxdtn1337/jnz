"""Offline JVM, GUI, ASM and packaged loader regression. Run after gradlew jar."""
import datetime
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import zipfile

ROOT = Path(__file__).resolve().parents[1]
COMPILER = Path(os.environ.get("J2RUST_TEST_COMPILER", ROOT / "out/j2rust.jar")).resolve()
OUT = ROOT / "out/verification/protection" / datetime.datetime.now().strftime("run-%Y%m%d-%H%M%S-%f")
JAVA = Path(shutil.which("java")).resolve()
JAVAC = JAVA.with_name("javac" + JAVA.suffix)
UTF8 = ["-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8"]
STEPS = []


def run(name, *args):
    print(name, flush=True)
    result = subprocess.run(args, cwd=ROOT, capture_output=True, timeout=600)
    output = result.stdout + result.stderr
    (OUT / (name + ".log")).write_bytes(output)
    STEPS.append({"name": name, "exit": result.returncode})
    if result.returncode:
        raise RuntimeError(output.decode("utf-8", "replace"))
    return result.stdout


def check():
    classes, preview = OUT / "classes", OUT / "preview"
    classes.mkdir()
    # A supplementary character spans the 24000-unit boundary.
    probe = OUT / "ProtectionProbe.java"
    source_text = (ROOT / "scripts/ProtectionProbe.java").read_text(encoding="utf-8")
    probe.write_text(source_text.replace("MASK_TEST_LONG_RECORD", "X" * 23999 + "𐐀" + "Y" * 31000), encoding="utf-8")
    run("compile", JAVAC, "-encoding", "UTF-8", "-source", "8", "-target", "8", "-g", "-cp", COMPILER,
        "-d", classes, probe)
    key = "dev/jnz/gui/MaskFixture.class"
    source = OUT / "original.jar"
    with zipfile.ZipFile(source, "w") as jar:
        jar.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nMain-Class: dev.jnz.gui.MaskFixture\r\n\r\n")
        jar.write(classes / key, key)
    cfg = OUT / "mixed.properties"
    cfg.write_text("input=original.jar\ninclude=dev/jnz/gui/MaskFixture#fold,dev/jnz/gui/MaskFixture#text\n"
                   "bytecode-profile=strong\nflow-profile=strong\nstring-cipher=mixed\nintegrity=jar\nstrict=true\n",
                   encoding="utf-8")
    run("probe", JAVA, *UTF8, "-Xverify:all", "-Djava.awt.headless=true", "-cp",
        os.pathsep.join(map(str, (classes, COMPILER))), "dev.jnz.gui.ProtectionProbe", cfg, classes, preview)
    runtimes = [JAVA]
    if os.name == "nt":
        for version in (17, 25):
            runtimes.extend(sorted(Path(os.environ["ProgramFiles"], "Java").glob(f"jdk-{version}*/bin/java.exe")))
    runtimes = list(dict.fromkeys(runtimes))
    expected = run("reference", JAVA, *UTF8, "-Xverify:all", "-jar", source)
    for path in sorted((OUT / "isolated").iterdir()):
        if run("pass-" + path.name, JAVA, *UTF8, "-Xverify:all", "-cp", path, "dev.jnz.gui.MaskFixture") != expected:
            raise AssertionError(path.name + " changed behavior")
    for i, runtime in enumerate(runtimes):
        if run(f"preview-{i}", runtime, *UTF8, "-Xverify:all", "-cp", preview, "dev.jnz.gui.MaskFixture") != expected:
            raise AssertionError("pre-obfuscated class differed")
    for mode, cipher in (("direct", "mixed"), ("full", "chacha20")):
        report, artifact = OUT / (mode + ".json"), OUT / (mode + ".jar")
        override = [] if cipher == "mixed" else ["--string-cipher", cipher]
        run(mode + "-build", JAVA, *UTF8, "-jar", COMPILER, "build", "--config", cfg, "--output", artifact,
            "--report", report, "--vm-coverage", mode, *override)
        data = json.loads(report.read_text(encoding="utf-8"))
        if data["skips"] or data["javaBridges"] or len(data["methods"]) != 2:
            raise AssertionError("unexpected native coverage")
        if data["preObfuscation"]["splitLiterals"] != 1 or data["preObfuscation"]["dynamicSites"] != 5:
            raise AssertionError("large literal was not split and protected")
        app = data["preObfuscation"]
        if not all(app[k] > 0 for k in ("sharedReturns", "floats", "localNames", "shuffledMethods", "debugEntries")):
            raise AssertionError(app)
        for group in ("preObfuscation", "loaderObfuscation"):
            stats = data[group]
            if not all(stats[k] > 0 for k in ("numbers", "arithmetic", "bitwise", "increments", "comparisons",
                                              "switches", "localSlots", "jumps", "dispatchers", "chachaLiterals")):
                raise AssertionError(stats)
            mixed = group == "loaderObfuscation" or cipher == "mixed"
            if stats["mixedLiterals"] != (stats["literals"] if mixed else 0):
                raise AssertionError(stats)
        with zipfile.ZipFile(artifact) as jar:
            loader = [jar.read(n) for n in jar.namelist() if n.startswith("dev/jnz/runtime/")]
            if b"MASK_TEST_" in jar.read(key) or any(b"org/bouncycastle" in item for item in loader):
                raise AssertionError("plaintext or provider dependency in output")
            if sum(item.count(b"M:") for item in loader) < data["loaderObfuscation"]["mixedLiterals"]:
                raise AssertionError("missing mixed records")
        run(mode + "-verify", JAVA, *UTF8, "-jar", COMPILER, "verify", "--input", artifact,
            "--sha256", hashlib.sha256(artifact.read_bytes()).hexdigest())
        for i, runtime in enumerate(runtimes):
            actual = run(f"{mode}-run-{i}", runtime, *UTF8, "-Xverify:all", "-jar", artifact)
            if actual != expected:
                raise AssertionError(f"{mode} result differs under {runtime}")
    return [str(java) for java in runtimes]


if __name__ == "__main__":
    OUT.mkdir(parents=True)
    print(OUT, flush=True)
    result = {"status": "failed", "steps": STEPS, "compiler": hashlib.sha256(COMPILER.read_bytes()).hexdigest()}
    try:
        result["runtimes"] = check()
        result["status"] = "passed"
    finally:
        (OUT / "results.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
        print(result["status"])
