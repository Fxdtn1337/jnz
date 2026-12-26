"""Compile and execute 12000 selected methods across packages using configurable large modules."""
import argparse
import datetime
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
import zipfile

ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compiler", type=Path, default=ROOT / "out/j2rust.jar")
    parser.add_argument("--backend", choices=["rust", "zig"], default="rust")
    parser.add_argument("--methods", type=int, default=12000)
    parser.add_argument("--module-methods", type=int, default=4096)
    parser.add_argument("--resume", type=Path, help="Resume verification of an already compiled fixture")
    args = parser.parse_args()
    work = args.resume.resolve() if args.resume else ROOT / "out/verification/bulk" / datetime.datetime.now().strftime("run-%Y%m%d-%H%M%S-%f")
    work.mkdir(parents=True, exist_ok=True)
    compiler = work / "compiler.jar"
    if not args.resume: shutil.copy2(args.compiler, compiler)
    facts = {"status": "failed", "selectedMethods": args.methods, "backend": args.backend, "steps": [],
             "compilerSha256": hashlib.sha256(compiler.read_bytes()).hexdigest()}
    java = Path(shutil.which("java")); javac = java.with_name("javac" + java.suffix)
    sep = ";" if sys.platform == "win32" else ":"
    def run(label, command, timeout=600):
        print(label, flush=True); start = time.monotonic()
        result = subprocess.run([str(x) for x in command], cwd=ROOT, capture_output=True, timeout=timeout)
        (work / (label + ".log")).write_bytes(result.stdout + result.stderr)
        facts["steps"].append({"name": label, "exit": result.returncode, "seconds": round(time.monotonic()-start, 2)})
        assert result.returncode == 0, (label, (result.stdout + result.stderr).decode("utf-8", "replace")[-3000:])
        return result.stdout
    try:
        assert args.methods % 100 == 0
        original = work / "input.jar"
        if not args.resume:
            run("compile-generator", [javac, "-encoding", "UTF-8", "-cp", ROOT / "libs/asm-9.10.1.jar", "-d", work, ROOT / "scripts/BulkFixture.java"])
            run("generate", [java, "-cp", str(work) + sep + str(ROOT / "libs/asm-9.10.1.jar"), "BulkFixture", original, args.methods // 100, 100])
        baseline = run("baseline", [java, "-Xverify:all", "-jar", original])
        output, report = work / "protected.jar", work / "report.json"
        command = [java, "-Xmx2g", "-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-jar", compiler, "build",
                   "--input", original, "--output", output, "--report", report, "--strict", "--include", "bulk/p*#m*",
                   "--pre-obfuscation", "off", "--native-backend", args.backend, "--module-methods", args.module_methods]
        build = (work / "compile-12000.log").read_text(encoding="utf-8", errors="replace") if args.resume else run("compile-12000", command, timeout=7200).decode("utf-8", "replace")
        obj = json.loads(report.read_text(encoding="utf-8"))
        assert len(obj["methods"]) == args.methods and not obj["skips"]
        expected_groups = (args.methods + (args.module_methods // 100) * 100 - 1) // ((args.module_methods // 100) * 100) if args.module_methods else 1
        assert obj["jniBridges"] == expected_groups, (obj["jniBridges"], expected_groups)
        from collections import Counter
        batches = [int(value) for value in re.findall(r"本批 (\d+) 个方法", build)]
        assert sum(batches) == args.methods and len(batches) == expected_groups, batches
        assert min(batches) >= min(1000, args.methods)
        for runtime in [java, Path("C:/Program Files/Java/jdk-17/bin/java.exe"), Path("C:/Program Files/Java/jdk-25.0.4/bin/java.exe")]:
            if runtime.is_file():
                actual = run("execute-" + runtime.parent.parent.name, [runtime, "-Xverify:all", "-Xcheck:jni", "-jar", output], timeout=600)
                lines = actual.decode("utf-8", "replace").splitlines()
                clean = []; index = 0
                while index < len(lines):
                    line = lines[index]; index += 1
                    if line.startswith("WARNING: JNI local refs:"):
                        assert index < len(lines) and "java.net.NetworkInterface.getAll" in lines[index]
                        while index < len(lines) and lines[index].startswith("\t"): index += 1
                    elif line.strip(): clean.append(line.strip())
                assert "\n".join(clean).encode() == baseline.strip(), (actual[-300:], baseline)
        run("verify-delivery", [java, "-jar", compiler, "verify", "--input", output, "--sha256", hashlib.sha256(output.read_bytes()).hexdigest()])
        facts.update(status="passed", batches=batches, modules=expected_groups, baseline=baseline.decode().strip(), converted=len(obj["methods"]),
                     skipped=len(obj["skips"]), crossPackagePrivateFieldAccess=True)
    finally:
        (work / "results.json").write_text(json.dumps(facts, ensure_ascii=False, indent=2)+"\n", encoding="utf-8")
        print(work, flush=True)


if __name__ == "__main__":
    main()
