"""Install pinned local APK tools. Builds remain offline after setup."""
import argparse
import concurrent.futures
import hashlib
import io
import json
from pathlib import Path
import struct
import time
import urllib.request
import zipfile
import zlib

ROOT = Path(__file__).resolve().parents[1]
URLS = {
    "r8.jar": "https://storage.googleapis.com/r8-releases/raw/8.3.37/r8lib.jar",
    "dex-tools-v2.4.zip": "https://github.com/pxb1988/dex2jar/releases/download/v2.4/dex-tools-v2.4.zip",
    "uber-apk-signer.jar": "https://github.com/patrickfav/uber-apk-signer/releases/download/v1.3.0/uber-apk-signer-1.3.0.jar",
}
NDK = "https://dl.google.com/android/repository/android-ndk-r27d-windows.zip"
SHA256 = {
    "r8.jar": "59753e70a74f918389cc87f1b7d66b5c0862932559167425708ded159e3de439",
    "dex-tools-v2.4.zip": "ee7c45eb3c1d2474a6145d8d447e651a736a22d9664b6d3d3be5a5a817dda23a",
    "uber-apk-signer.jar": "e1299fd6fcf4da527dd53735b56127e8ea922a321128123b9c32d619bba1d835",
    "aapt2.jar": "accc1e00e028708576dd207ffce67425d55779db3b824918d70302b2a2a3664b",
    "android.jar": "84072541cbb711eff89f7277100ff854929a446dba7ceb1b195c340e0b4fd3cb",
}


def request(url, start=None, end=None):
    headers = {"User-Agent": "J2Rust-Android-Setup/1", "Accept-Encoding": "identity"}
    if start is not None:
        headers["Range"] = f"bytes={start}-{end}"
    for attempt in range(6):
        try:
            opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
            with opener.open(urllib.request.Request(url, headers=headers), timeout=35) as response:
                data = response.read()
                if start is not None and (response.status != 206 or len(data) != end - start + 1):
                    raise IOError("server did not return the requested range")
                return data, dict(response.headers)
        except Exception:
            if attempt == 5:
                raise
            time.sleep(min(1 + attempt, 4))


def download(url, path):
    if path.is_file():
        try:
            with zipfile.ZipFile(path) as archive:
                if archive.testzip() is None and hashlib.sha256(path.read_bytes()).hexdigest() == SHA256.get(path.name):
                    return
        except zipfile.BadZipFile:
            pass
    _, headers = request(url, 0, 0)
    size = int(headers["Content-Range"].split("/")[-1])
    chunks = path.with_suffix(path.suffix + ".chunks")
    chunks.mkdir(exist_ok=True)
    block = 256 * 1024

    def fetch(start):
        end = min(size, start + block) - 1
        dest = chunks / str(start)
        if not dest.exists() or dest.stat().st_size != end - start + 1:
            dest.write_bytes(request(url, start, end)[0])
        return dest

    offsets = list(range(0, size, block))
    with concurrent.futures.ThreadPoolExecutor(6) as executor:
        for n, _ in enumerate(executor.map(fetch, offsets), 1):
            if n % 10 == 0 or n == len(offsets):
                print(f"{path.name} {n}/{len(offsets)}", flush=True)
    temp = path.with_suffix(".download")
    with temp.open("wb") as output:
        for start in offsets:
            output.write((chunks / str(start)).read_bytes())
    with zipfile.ZipFile(temp) as archive:
        bad = archive.testzip()
        if bad:
            raise IOError(f"invalid ZIP member {bad}")
    if hashlib.sha256(temp.read_bytes()).hexdigest() != SHA256[path.name]:
        raise IOError(f"SHA-256 mismatch for {path.name}")
    temp.replace(path)


def ndk_sysroot(root, api):
    """Fetch official NDK link stubs by ZIP ranges. This subset supports Zig, without NDK Clang."""
    size = 781506724
    tail = request(NDK, size - 65557, size - 1)[0]
    eocd = tail.rfind(b"PK\x05\x06")
    if eocd < 0:
        raise IOError("NDK ZIP end record missing")
    central_size, central_offset = struct.unpack_from("<II", tail, eocd + 12)
    central = request(NDK, central_offset, central_offset + central_size - 1)[0]
    fake = io.BytesIO(central + struct.pack("<4s4H2IH", b"PK\x05\x06", 0, 0,
                       struct.unpack_from("<H", tail, eocd + 10)[0],
                       struct.unpack_from("<H", tail, eocd + 10)[0], central_size, 0, 0))
    prefix = "android-ndk-r27d/toolchains/llvm/prebuilt/windows-x86_64/"
    selected = []
    with zipfile.ZipFile(fake) as directory:
        for info in directory.infolist():
            if info.filename in ("android-ndk-r27d/NOTICE", "android-ndk-r27d/NOTICE.toolchain", "android-ndk-r27d/source.properties"):
                selected.append((info, root / "ndk" / Path(info.filename).name))
                continue
            rel = info.filename.removeprefix(prefix)
            if rel == info.filename:
                continue
            if (rel.startswith("sysroot/usr/lib/") and f"/{api}/" in rel
                    and rel.endswith((".so", ".o"))) or rel in ("sysroot/usr/include/stdlib.h", "NOTICE", "sysroot/NOTICE"):
                selected.append((info, root / "ndk/toolchains/llvm/prebuilt/windows-x86_64" / rel))

    def extract(item):
        info, path = item
        if path.is_file() and zlib.crc32(path.read_bytes()) == info.CRC:
            return
        header = request(NDK, info.header_offset, info.header_offset + 29)[0]
        name, extra = struct.unpack_from("<HH", header, 26)
        begin = info.header_offset + 30 + name + extra
        raw = request(NDK, begin, begin + info.compress_size - 1)[0]
        data = zlib.decompress(raw, -15) if info.compress_type == zipfile.ZIP_DEFLATED else raw
        if len(data) != info.file_size or zlib.crc32(data) != info.CRC:
            raise IOError(f"NDK member checksum failed {info.filename}")
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)

    with concurrent.futures.ThreadPoolExecutor(6) as executor:
        for n, _ in enumerate(executor.map(extract, selected), 1):
            if n % 10 == 0 or n == len(selected):
                print(f"NDK API {api} link files {n}/{len(selected)}", flush=True)
    for triple in ("aarch64-linux-android", "arm-linux-androideabi", "i686-linux-android", "x86_64-linux-android"):
        (root / "ndk/toolchains/llvm/prebuilt/windows-x86_64/sysroot/usr/include" / triple).mkdir(exist_ok=True)
    (root / "ndk/J2RUST-LINK-SUBSET.txt").write_text(
        f"Official NDK r27d ZIP link-file subset for Zig API {api}.\nNDK Clang is not installed.\nSource {NDK}\n", encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dir", type=Path, default=ROOT / "out/tools/android")
    parser.add_argument("--ndk-api", type=int, help="Also fetch the NDK Bionic link files for Zig at this API")
    parser.add_argument("--verification-tools", action="store_true", help="Install Windows AAPT2 and a framework JAR for resource regression")
    args = parser.parse_args()
    root = args.dir.resolve()
    root.mkdir(parents=True, exist_ok=True)
    if args.verification_tools:
        URLS.update({
            "aapt2.jar": "https://dl.google.com/dl/android/maven2/com/android/tools/build/aapt2/8.3.2-10880808/aapt2-8.3.2-10880808-windows.jar",
            "android.jar": "https://repo.maven.apache.org/maven2/com/google/android/android/4.1.1.4/android-4.1.1.4.jar",
        })
    with concurrent.futures.ThreadPoolExecutor(3) as executor:
        list(executor.map(lambda item: download(item[1], root / item[0]), URLS.items()))
    with zipfile.ZipFile(root / "dex-tools-v2.4.zip") as archive:
        for name in archive.namelist():
            parts = Path(name).parts
            if len(parts) > 1:
                path = root / "dex-tools" / Path(*parts[1:])
                if name.endswith("/"):
                    path.mkdir(parents=True, exist_ok=True)
                else:
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_bytes(archive.read(name))
    if args.ndk_api:
        ndk_sysroot(root, args.ndk_api)
    if args.verification_tools:
        with zipfile.ZipFile(root / "aapt2.jar") as archive:
            (root / "aapt2.exe").write_bytes(archive.read("aapt2.exe"))
    facts = {name: {"url": url, "sha256": hashlib.sha256((root / name).read_bytes()).hexdigest()}
             for name, url in URLS.items()}
    (root / "installed.json").write_text(json.dumps(facts, indent=2) + "\n", encoding="utf-8")
    print(f"Android tools ready in {root}", flush=True)


if __name__ == "__main__":
    main()
