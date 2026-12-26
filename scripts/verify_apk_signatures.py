"""Execute injected signature guards against Android public API test doubles."""
import argparse
from pathlib import Path
import shutil
import subprocess
import zipfile
import sys

ROOT = Path(__file__).resolve().parents[1]
SOURCES = {
    "android/content/Context.java": '''package android.content; public class Context {
        public android.content.pm.PackageManager getPackageManager(){return new android.content.pm.PackageManager();}
        public String getPackageName(){return "test.application";} }''',
    "android/app/Application.java": '''package android.app; public class Application extends android.content.Context {
        public static int calls; public void onCreate(){calls++;} }''',
    "android/os/Build.java": '''package android.os; public class Build { public static class VERSION { public static int SDK_INT=26; } }''',
    "android/content/pm/Signature.java": '''package android.content.pm; public class Signature {
        private byte[] bytes; public Signature(byte[] b){bytes=b;} public byte[] toByteArray(){return bytes;} }''',
    "android/content/pm/SigningInfo.java": '''package android.content.pm; public class SigningInfo {
        public Signature[] getApkContentsSigners(){return PackageManager.signatures();} }''',
    "android/content/pm/PackageInfo.java": '''package android.content.pm; public class PackageInfo {
        public Signature[] signatures=PackageManager.signatures(); public SigningInfo signingInfo=new SigningInfo(); }''',
    "android/content/pm/PackageManager.java": '''package android.content.pm; public class PackageManager {
        public static byte[] CERTIFICATE; public static int COUNT=1,lastFlags;
        public static Signature[] signatures(){Signature[] s=new Signature[COUNT]; for(int i=0;i<s.length;i++)s[i]=new Signature(CERTIFICATE); return s;}
        public PackageInfo getPackageInfo(String name,int flags){lastFlags=flags; return new PackageInfo();} }''',
    "androidtest/CustomApp.java": '''package androidtest; public final class CustomApp extends android.app.Application {
        @Override public void onCreate(){super.onCreate();} }''',
    "androidtest/EmptyApp.java": '''package androidtest; public final class EmptyApp extends android.app.Application {}''',
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compiler", type=Path, default=ROOT / "out/j2rust.jar")
    parser.add_argument("--apk", type=Path)
    parser.add_argument("--roundtrip", type=Path, help="JAR produced by the protected APK DEX roundtrip")
    args = parser.parse_args()
    apk = args.apk or sorted((ROOT / "out/verification/apk").glob("run-*/input.apk"))[-1]
    work = ROOT / "out/verification/apk-signature-guards"
    work.mkdir(parents=True, exist_ok=True)
    for name, text in SOURCES.items():
        path = work / "source" / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")
    java = Path(shutil.which("java"))
    javac = java.with_name("javac" + java.suffix)
    classes = work / "classes"
    classes.mkdir(exist_ok=True)
    sep = ";" if sys.platform == "win32" else ":"
    compile_command = [str(javac), "-encoding", "UTF-8", "-source", "8", "-target", "8", "-cp", str(args.compiler), "-d", str(classes)]
    compile_command += [str(path) for path in (work / "source").rglob("*.java")]
    compile_command += [str(ROOT / "scripts/ApkProtectionProbe.java")]
    commands = [("compile", compile_command), ("execute", [str(java), "-Xverify:all", "-cp", str(classes) + sep + str(args.compiler), "dev.jnz.ApkProtectionProbe", str(apk), str(classes)])]
    if args.roundtrip:
        commands.append(("packaged", [str(java), "-Xverify:all", "-cp", str(classes) + sep + str(args.compiler),
            "dev.jnz.ApkProtectionProbe", str(apk), str(args.roundtrip), str(ROOT / "out/tools/android/uber-apk-signer.jar")]))
    for name, command in commands:
        result = subprocess.run(command, cwd=ROOT, capture_output=True, timeout=90)
        (work / (name + ".log")).write_bytes(result.stdout + result.stderr)
        print((result.stdout + result.stderr).decode("utf-8", "replace"), end="")
        if result.returncode:
            raise SystemExit(result.returncode)
    print(work)


if __name__ == "__main__":
    main()
