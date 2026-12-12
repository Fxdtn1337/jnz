"""Build a real bootJar offline and run the original and native HTTP probes."""
import argparse
import datetime
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import zipfile

ROOT = Path(__file__).resolve().parents[1]
FIXTURE = ROOT / "scripts/spring-boot"
CLASSES = "BOOT-INF/classes/"
MANIFEST = "META-INF/MANIFEST.MF"
UTF8 = ["-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8"]


def check(value, message):
    if not value:
        raise AssertionError(message)


def validate_package(original, output, alternate, java, run):
    with zipfile.ZipFile(original) as before, zipfile.ZipFile(output) as after:
        expected = before.read(MANIFEST)
        if alternate:
            expected = expected.replace(b"Start-Class: probe.Application", b"Start-Class: probe.Alternate")
            def fields(data):
                return sorted(data.replace(b"\r\n ", b"").splitlines())
            check(fields(after.read(MANIFEST)) == fields(expected), "unexpected manifest field change")
        else:
            check(after.read(MANIFEST) == expected, "auto selection changed manifest bytes")
        check(any(e.comment.startswith(b"UNPACK:") for e in before.infolist()), "missing requiresUnpack fixture")
        for entry in before.infolist():
            name = entry.filename
            if name == MANIFEST or name.startswith(CLASSES) and name.endswith(".class"):
                continue
            check(before.read(name) == after.read(name), "changed launcher, dependency or resource: " + name)
            if name.startswith("BOOT-INF/lib/") and not entry.is_dir():
                item = after.getinfo(name)
                check(item.compress_type == zipfile.ZIP_STORED and item.comment == entry.comment, name)
        additions = set(after.namelist()) - set(before.namelist())
        check(additions and all(n.startswith(CLASSES) for n in additions), "runtime outside application classpath")
        check(any(n.endswith("/catalog.bin") for n in additions), "missing module catalog")
        stage = output.with_suffix(".classes")
        stage.mkdir()
        methods = {"Alternate" if alternate else "Application": "main", "Controller": "handle", "Calculator": "twice"}
        for owner in methods:
            (stage / (owner + ".class")).write_bytes(after.read(CLASSES + "probe/" + owner + ".class"))
        listing = run(output.stem + "-javap", [java.with_name("javap" + java.suffix), "-p",
                      *(stage / (owner + ".class") for owner in methods)])
        for method in methods.values():
            check(any(" native " in line and " " + method + "(" in line for line in listing.splitlines()),
                  "missing native declaration for " + method)


def exercise(folder, compiler, jvms, steps, boot3):
    def run(label, command, reject=False):
        print(label, flush=True)
        proc = subprocess.run(list(map(str, command)), cwd=ROOT, capture_output=True, timeout=600)
        log = (proc.stdout + proc.stderr).decode("utf-8", "replace")
        (folder / (label + ".log")).write_text(log, encoding="utf-8")
        steps.append(dict(name=label, exit=proc.returncode))
        check((proc.returncode != 0) == reject, label + "\n" + log)
        return log

    gradle = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    run("bootJar", [gradle, "--offline", "-p", FIXTURE, *(["-Pboot3"] if boot3 else []), "bootJar"])
    source = FIXTURE / ("build/boot3" if boot3 else "build") / "libs/boot-probe.jar"
    runner = [jvms[0], *UTF8, "-jar", compiler]
    original = ["-Xverify:all", "-jar", source]
    for index, java in enumerate(jvms):
        check("RESULT=boot-42" in run(f"original-{index}", [java, *UTF8, *original]), "original HTTP result")

    report = folder / "inspect.json"
    inspect = [*runner, "inspect", "--input", source, "--main-class", "auto", "--report", report]
    run("inspect", [*inspect, "--include", "probe/Calculator#twice", "--strict"])
    data = json.loads(report.read_text(encoding="utf-8"))
    check({(m["class"], m["method"]) for m in data["methods"]} ==
          {("probe/Application", "main"), ("probe/Calculator", "twice")}, "main-class auto selection")
    run("excluded", [*runner, "inspect", "--input", source, "--main-class", "auto",
                     "--exclude", "probe/Application#main", "--report", folder / "excluded.json"], reject=True)
    check(json.loads((folder / "excluded.json").read_text(encoding="utf-8"))["status"] == "entry-rejected",
          "excluded application main was not rejected")
    for mode in ("embedded", "external"):
        alternate = mode == "external"
        target = folder / (mode + " probe.jar")
        report = folder / (mode + ".json")
        entry = "probe.Alternate" if alternate else "probe.Application"
        selection = ["--include", "probe/Controller#handle,probe/Calculator#twice", "--strict"] if alternate else []
        run(mode + "-build", [*runner, "build", "--input", source, "--output", target, "--report", report,
                              "--native-output", mode, "--integrity", "jar", "--main-class",
                              entry if alternate else "auto", *selection])
        data = json.loads(report.read_text(encoding="utf-8"))
        main = data["entrypoint"]
        check(main["class"] == entry and main["launcher"].endswith(".JarLauncher") and main["converted"],
              "wrong application entry")
        check(all(m["entry"].startswith(CLASSES) for m in data["methods"]), "launcher selected")
        check({"main", "handle", "twice"} <= {m["method"] for m in data["methods"]}, "missing native method")
        validate_package(source, target, alternate, jvms[0], run)
        run(mode + "-verify", [*runner, "verify", "--input", target, "--sha256",
                               hashlib.sha256(target.read_bytes()).hexdigest()])
        for index, java in enumerate(jvms):
            log = run(f"{mode}-launch-{index}", [java, *UTF8, "-Xverify:all", "-jar", target])
            check("RESULT=boot-42" in log and ("ALTERNATE" in log) == alternate, "unexpected HTTP result")
        if not alternate:
            changed = folder / "changed.jar"
            with zipfile.ZipFile(target) as before, zipfile.ZipFile(changed, "w") as after:
                for item in before.infolist():
                    content = before.read(item)
                    if item.filename == CLASSES + "application.properties":
                        content += b"\nprobe.prefix=changed\n"
                    after.writestr(item, content)
            error = run("changed", [jvms[0], *UTF8, "-jar", changed], reject=True)
            check("JAR 完整性校验失败" in error and "RESULT=" not in error, "missing JAR integrity failure")
            error = run("rebuild", [*runner, "build", "--input", target, "--output", folder / "rebuilt.jar"],
                        reject=True)
            check("运行时命名空间" in error, "second conversion was not rejected")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compiler", type=Path, default=ROOT / "out/j2rust.jar")
    parser.add_argument("--java", type=Path, action="append", help="JVM to test (repeatable, default: java on PATH)")
    parser.add_argument("--boot3", action="store_true", help="use Spring Boot 3.3.5 and Java 17+")
    args = parser.parse_args()
    jvms = args.java or [Path(shutil.which("java")).resolve()]
    folder = ROOT / "out/verification/spring-boot" / datetime.datetime.now().strftime("run-%Y%m%d-%H%M%S-%f")
    folder.mkdir(parents=True)
    compiler = folder / "compiler.jar"
    shutil.copyfile(args.compiler, compiler)
    results = dict(status="failed", boot="3.3.5" if args.boot3 else "2.7.18",
                   compiler=hashlib.sha256(compiler.read_bytes()).hexdigest(),
                   jvms=list(map(str, jvms)), steps=[])
    try:
        exercise(folder, compiler, jvms, results["steps"], args.boot3)
        results["status"] = "passed"
    finally:
        (folder / "results.json").write_text(json.dumps(results, indent=2), encoding="utf-8")
        print(results["status"], folder)
