"""Prepare the verified Microsoft iOS runtime and its matching Objective-C wrappers."""
import concurrent.futures
import hashlib
import io
import json
from pathlib import Path
import shutil
import tempfile
import urllib.request
import zipfile

VERSION = "1.22.0"
RUNTIME = "f217402897f40ebba457e2421bc0a4702771968e"
SPECS = "af9844056036df213f8f6acdb1f7a265f250fbfc"
SHA256 = "d571e63a2329baacb713f441e65ad75284de354db6e1ac435fe4bebbb417986a"
ROOT = Path(__file__).resolve().parent / ".runtime"


def fetch(url):
    with urllib.request.urlopen(url, timeout=90) as source:
        return source.read()


def prepare():
    ROOT.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=ROOT) as staging:
        stage = Path(staging)
        for name in ("onnxruntime-c", "onnxruntime-objc"):
            # CocoaPods partitions pod names by the first three characters of their MD5.
            prefix = "/".join(hashlib.md5(name.encode()).hexdigest()[:3])
            content = fetch(f"https://raw.githubusercontent.com/CocoaPods/Specs/{SPECS}/Specs/{prefix}/{name}/{VERSION}/{name}.podspec.json")
            folder = stage / name
            folder.mkdir()
            (folder / (name + ".podspec.json")).write_bytes(content)
            if name.endswith("objc"):
                spec = json.loads(content)["subspecs"][0]
                def wrapper(path):
                    target = folder / path
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_bytes(fetch(f"https://raw.githubusercontent.com/microsoft/onnxruntime/{RUNTIME}/{path}"))
                with concurrent.futures.ThreadPoolExecutor(max_workers=5) as workers:
                    list(workers.map(wrapper, ["LICENSE"] + spec["source_files"]))
        name = "microsoft.ml.onnxruntime"
        archive = fetch(f"https://api.nuget.org/v3-flatcontainer/{name}/{VERSION}/{name}.{VERSION}.nupkg")
        if hashlib.sha256(archive).hexdigest() != SHA256:
            raise ValueError("Unexpected Microsoft runtime checksum")
        folder = stage / "onnxruntime-c"
        with zipfile.ZipFile(io.BytesIO(archive)) as package:
            (folder / "LICENSE").write_bytes(package.read("LICENSE"))
            headers = folder / "Headers"
            headers.mkdir()
            for item in package.namelist():
                if item.startswith("build/native/include/") and item.endswith(".h"):
                    (headers / Path(item).name).write_bytes(package.read(item))
            with zipfile.ZipFile(io.BytesIO(package.read("runtimes/ios/native/onnxruntime.xcframework.zip"))) as framework:
                framework.extractall(folder)
        for folder in stage.iterdir():
            shutil.copytree(folder, ROOT / folder.name, dirs_exist_ok=True)
    print("Verified ONNX Runtime for iOS.")


if __name__ == "__main__":
    prepare()
