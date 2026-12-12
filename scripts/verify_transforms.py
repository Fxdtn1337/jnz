"""Java 8 字节码处理器逐项差分测试。项目根目录运行 python scripts/verify_transforms.py。"""
from pathlib import Path
import json
import subprocess
import zipfile
import os
import sys

ROOT = Path(__file__).resolve().parents[1]
WORK = ROOT / "build" / "verify-transforms"
TOOL = ROOT / "out" / "j2rust.jar"
PASSES = ("FlowIRRoundTrip SSARoundTrip ControlflowFlatteningSSA ControlflowFlattening ControlflowJump "
          "ArithmeticSubstitute NumberBasicEncrypt StringArrayedEncrypt RuntimeMaterial AntiLLM").split()
SOURCE = r"""
public class Probe {
    static String mark = "pool-check-\u0000\u4e2d\ud83c\udf40";
    int data;
    Probe(int data) { this.data = data; }
    static int loop(int n) {
        int x = 0, y = 3;
        for (int i = 0; i < n; ++i) {
            if ((i & 1) == 0) x += i ^ y;
            else x -= y | i;
            y = (x & 15) + 1;
        }
        return x;
    }
    static int cases(int n) {
        switch(n) {
            case 0: return 10;
            case 1: return 20;
            case 2: return 7;
            case 3: return 9;
            default: return -1;
        }
    }
    static int exceptions(int x) {
        try { return 66 / x; }
        catch (ArithmeticException e) { return 100; }
        finally { x++; }
    }
    static long wide(long a) { return (a - 0x123456789abcdefL) + Long.MIN_VALUE; }
    static String label(int x) { return "prefix-marker:" + x + ":tail-marker"; }
    public static void main(String[] args) {
        if (mark != "pool-check-\u0000\u4e2d\ud83c\udf40") throw new AssertionError();
        int result = 0;
        for (int i = -100; i < 120; i++)
            result = result * 31 + new Probe(loop(i)).data + cases(i) + exceptions(i);
        System.out.println(result + "/" + mark.hashCode() + "/" + wide(Long.MAX_VALUE));
        System.out.println(Float.floatToRawIntBits(-0.0f));
        System.out.println(Double.doubleToRawLongBits(-3.14567));
        System.out.println(label(11));
    }
}
"""

def run(*args, success=True):
    p = subprocess.run(list(map(str, args)), cwd=WORK, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=480)
    text = p.stdout.decode("utf8", "replace")
    if (p.returncode == 0) != success:
        raise RuntimeError(str(args) + "\n" + text[:4000])
    return text

def build(jdk, version):
    javac = jdk / 'bin/javac.exe' if jdk else 'javac'
    classes = WORK / ('classes' + version)
    classes.mkdir(exist_ok=True)
    run(javac, '-encoding', 'UTF-8', '-g', '-d', classes, 'Probe.java')
    src = WORK / ('source' + version + '.jar')
    with zipfile.ZipFile(src, 'w') as z:
        z.writestr('META-INF/MANIFEST.MF', 'Manifest-Version: 1.0\r\nMain-Class: Probe\r\n\r\n')
        z.writestr('payload.txt', 'unchanged')
        z.write(classes/'Probe.class', 'Probe.class')
    return src

def transform(src, name, *extra):
    dest = WORK / (src.stem + '-' + name + '.jar')
    report = dest.with_suffix('.json')
    run('java', '-Djnz.debug=true', '-jar', TOOL, 'obfuscate', '--input', src,
        '--output', dest, '--report', report, '--transforms', name, *extra)
    return dest, json.loads(report.read_text('utf8'))['transforms']

def execute(java, jar):
    return run(java, '-Xverify:all', '-jar', jar)

def verify():
    WORK.mkdir(parents=True, exist_ok=True)
    (WORK/'Probe.java').write_text(SOURCE, 'utf8')
    with zipfile.ZipFile(TOOL) as tool:
        classes = [n for n in tool.namelist() if n.startswith('dev/jnz/frontend/transform/') and n.endswith('.class')]
        assert classes and all(int.from_bytes(tool.read(n)[6:8], 'big') == 52 for n in classes)
        assert not any(n.startswith(('kotlin/', 'net/spartanb312/')) for n in tool.namelist())
    src = build(None, '8')
    baseline = execute('java', src)
    with zipfile.ZipFile(src) as z:
        original = z.read('Probe.class')
    assert int.from_bytes(original[6:8], 'big') == 52, 'Use Java 8 javac on PATH'
    for name in PASSES + ['all']:
        dest, counts = transform(src, name)
        assert set(counts) == (set(PASSES) if name == 'all' else {name})
        assert min(counts.values()) > 0, counts
        assert execute('java', dest) == baseline, name
        with zipfile.ZipFile(dest) as z:
            changed = z.read('Probe.class')
            assert changed != original and z.read('payload.txt') == b'unchanged'
            assert b'grunt' not in changed.lower()
            if name in ('StringArrayedEncrypt','all'):
                assert b'pool-check-' not in changed and b'$jnz$strings' in changed
            if name in ('RuntimeMaterial','all'):
                assert b'$jnz$shareA' in changed and b'$jnz$status' in changed
            if name in ('AntiLLM','all'):
                assert any(n.startswith('META-INF/j2rust/analysis/') for n in z.namelist())
                assert any(n.startswith('dev/jnz/internal/Index') for n in z.namelist())
        print('PASS', name, counts, flush=True)
    (WORK/'form.properties').write_text("input=source8.jar\noutput=gui.jar\ntransforms=ControlflowJump\n", 'utf8')
    run('javac', '-encoding', 'UTF-8', '-cp', TOOL, '-d', WORK, ROOT/'scripts/TransformProbe.java')
    print(run('java', '-Xverify:all', '-Djava.awt.headless=true', '-cp',
              os.pathsep.join(map(str, (WORK, TOOL))), 'dev.jnz.gui.TransformProbe'), flush=True)
    for bad in ['ClassRenamer','NativeCandidate','ControlflowJump,ControlflowJump','unknown']:
        run('java', '-jar', TOOL, 'obfuscate', '--input', src, '--output', 'bad.jar',
            '--transforms', bad, success=False)
    dest, counts = transform(src, 'all', '--exclude', 'Probe')
    with zipfile.ZipFile(dest) as z:
        assert not any(counts.values()) and z.read('Probe.class') == original
    print('PASS exclusions, invalid options')
    report = WORK/'inspect.json'
    run('java','-jar', TOOL, 'inspect', '--input', src, '--report', report,'--transforms','all')
    assert min(json.loads(report.read_text('utf8'))['transforms'].values()) > 0
    print('PASS inspect')
    dest, counts = transform(src, 'StringArrayedEncrypt', '--include', 'Probe#label')
    assert execute('java', dest) == baseline and counts['StringArrayedEncrypt'] > 0
    with zipfile.ZipFile(dest) as z:
        assert any('$jnz$pool' in name for name in z.namelist())
        assert b'prefix-marker:' not in z.read('Probe.class') and b'pool-check-' in z.read('Probe.class')
    print('PASS method selection')
    long_text = 'x' * 20999 + '🍀' + 'Y' * 33000
    (WORK/'Probe.java').write_text(SOURCE.replace('prefix-marker:', long_text), 'utf8')
    long_jar = build(None, 'long')
    encrypted, _ = transform(long_jar, 'StringArrayedEncrypt')
    assert execute('java', long_jar) == execute('java', encrypted)
    with zipfile.ZipFile(encrypted) as z:
        assert b'x' * 128 not in z.read('Probe.class')
    (WORK/'Probe.java').write_text(SOURCE, 'utf8')
    print('PASS long UTF-16 split')
    if '--native' in sys.argv:
        artifact = WORK/'native.jar'
        run('java', '-jar', TOOL, 'build', '--input', src, '--output', artifact,
            '--targets', 'host', '--transforms', 'all')
        assert execute('java', artifact) == baseline
        details = json.loads((WORK/'native.jar.reports/frontend-skips.json').read_text('utf8'))
        assert details['status'] == 'built' and min(details['transforms'].values()) > 0
        print('PASS host build', len(details['methods']), 'methods', flush=True)
    home = Path(os.environ.get('JAVA_HOME',''))
    java = home/'bin/java.exe'
    if java.exists() and '17.' in run(java, '-version'):
        src = build(home, '17')
        dest, counts = transform(src, 'all')
        assert execute(java, dest) == execute(java, src)
        with zipfile.ZipFile(dest) as z:
            assert b'prefix-marker:' not in z.read('Probe.class')
        print('PASS Java 17',counts)
    matrix = ROOT / 'demo/JvmSyntaxMatrix.jar'
    if matrix.exists():
        dest, counts = transform(matrix, 'all')
        for jvm in ['java', java, Path('C:/Program Files/Java/jdk-25.0.4/bin/java.exe')]:
            if jvm != 'java' and not jvm.exists():
                continue
            original = execute(jvm, matrix)
            changed = execute(jvm, dest)
            if original != changed:
                import difflib
                print(''.join(difflib.unified_diff(original.splitlines(True), changed.splitlines(True)))[:1500])
            assert 'JVM_MATRIX_OK' in changed and original == changed
            print('PASS matrix', jvm, flush=True)

if __name__ == '__main__':
    verify()
