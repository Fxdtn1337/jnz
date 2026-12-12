"""用本地 JDK 构建数值样例，比较原始输出、原生输出和动态库中的位模式。"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import struct
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
MARKERS = {"int": ("I", 0x432F8D7B), "long": ("Q", 0x1628394A5B6C7D8E),
           "float": ("f", 91827.125), "double": ("d", 524381.6271948125)}
METHODS = ("wide", "single", "twice", "count", "identity", "zeros", "caught", "large")
SOURCE = """
public final class Numeric {
    static long wide(long n) { return n ^ 0x1628394a5b6c7d8eL; }
    static float single(float n) { return n * 91827.125f; }
    static double twice(double n) { return n + 524381.6271948125; }
    static int count(int n) { n -= 14839; return n ^ 0x432f8d7b; }
    static int identity(int n) { return n; }
    static double zeros(boolean n) { return n ? -0.0d : 0.0d; }
    static int caught(int n) { try { return 1/n; } catch (ArithmeticException e) { return 37; } }
    static int large(int n) { /* increments */ return n; }
    public static void main(String[] args) {
        for (int n : new int[]{Integer.MIN_VALUE, -1, 0, 1, Integer.MAX_VALUE}) {
            System.out.println(wide(n) + " " + Float.floatToRawIntBits(single(n)) + " " +
                Double.doubleToRawLongBits(twice(n)) + " " + count(n) + " " + identity(n) + " " +
                Double.doubleToRawLongBits(zeros(n < 0)) + " " + caught(n) + " " + large(n));
        }
    }
}
""".replace("/* increments */", " ".join(f"n += {i};" for i in range(1, 131)))


def run(*args):
    proc = subprocess.run(list(map(str, args)), cwd=ROOT, capture_output=True, timeout=600)
    if proc.returncode:
        raise RuntimeError((proc.stdout + proc.stderr).decode("utf8", "replace"))
    return proc.stdout


def check(condition, message):
    if not condition:
        raise AssertionError(message)


def verify(work, compiler, java, baseline, backend, old):
    name = ("before-" if old else "after-") + backend
    output = work / (name + ".jar")
    report = work / (name + ".json")
    log = run(java[0], "-Dfile.encoding=UTF-8", "-jar", compiler, "build", "--input", work / "plain.jar",
              "--output", output, "--report", report, "--native-backend", backend, "--native-output", "external",
              "--vm-coverage", "direct", "--pre-obfuscation", "off", "--strict",
              "--include", ",".join("Numeric#" + method for method in METHODS))
    (work / (name + ".log")).write_bytes(log)
    data = json.loads(report.read_text(encoding="utf8"))
    rows = {row["method"]: row for row in data["methods"]}
    check(set(rows) == set(METHODS) and not data["skips"], "unexpected conversion coverage")
    for method, row in rows.items():
        check(row["backend"] == ("vm" if method == "caught" else "direct"), method)
    for jvm in java:
        check(run(jvm, "-Xverify:all", "-jar", output) == baseline[jvm], f"{name} differs on {jvm}")
    library, = data["externalLibraries"]
    native = (work / library).read_bytes()
    with zipfile.ZipFile(output) as jar:
        route, = [int(path.rsplit("/", 1)[1]) for path in jar.namelist()
                  if re.fullmatch(r"META-INF/jnz/[^/]+/classes/\d+", path)]
        owner = jar.read("Numeric.class")
    hits = {}
    for label, (fmt, value) in MARKERS.items():
        hits[label] = native.count(struct.pack("<" + fmt, value))
        if not old:
            check(hits[label] == 0, f"{name} retained {label} bytes")
            check(struct.pack(">" + fmt, value) not in owner, f"class retained {label} bytes")
    if not old:
        check(route not in {row["id"] for row in rows.values()}, "route reuses method index")
        build = work / (name + ".jar.build")
        module, = list(build.rglob("module.rs" if backend == "rust" else "module.zig"))
        check((module.parent / f"n{route}.bin").is_file(), "registration route missing")
        for method, count in zip(METHODS, (1, 1, 1, 2, 0, 2, 0, 130)):
            pool = module.parent / ("c%d.bin" % rows[method]["id"])
            check(pool.stat().st_size == 28 + count * 8 if count else not pool.exists(), method)
    return {"compiler": hashlib.sha256(compiler.read_bytes()).hexdigest(), "route": route,
            "library": library, "literal_hits": hits, "matching_jvms": list(map(str, java))}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compiler", type=Path, default=ROOT / "out/j2rust.jar")
    parser.add_argument("--before", type=Path, help="可选的修改前编译器")
    parser.add_argument("--java", type=Path, action="append", default=[])
    args = parser.parse_args()
    java = [p.resolve() for p in args.java] or [Path(shutil.which("java")).resolve()]
    parent = ROOT / "out/verification"
    parent.mkdir(parents=True, exist_ok=True)
    work = Path(tempfile.mkdtemp(prefix="native-constants-", dir=parent))
    print(work, flush=True)
    source = work / "Numeric.java"
    source.write_text(SOURCE, encoding="ascii")
    run(java[0].with_name("javac" + java[0].suffix), "-source", "8", "-target", "8", "-d", work, source)
    with zipfile.ZipFile(work / "plain.jar", "w") as jar:
        jar.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nMain-Class: Numeric\r\n\r\n")
        jar.write(work / "Numeric.class", "Numeric.class")
    baseline = {jvm: run(jvm, "-Xverify:all", "-jar", work / "plain.jar") for jvm in java}
    check(all(len(lines.splitlines()) == 5 for lines in baseline.values()), "empty baseline")
    results = {}
    for old, path in [(False, args.compiler), (True, args.before)]:
        if not path:
            continue
        compiler = work / ("previous.jar" if old else "current.jar")
        shutil.copyfile(path, compiler)
        for backend in ("rust", "zig"):
            label = ("before-" if old else "after-") + backend
            results[label] = verify(work, compiler, java, baseline, backend, old)
            print(label, results[label]["literal_hits"], flush=True)
    (work / "results.json").write_text(json.dumps(results, indent=2), encoding="utf8")


if __name__ == "__main__":
    main()
