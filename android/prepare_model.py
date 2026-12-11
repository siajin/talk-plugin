"""Fetch and verify the on-device Korean redaction model before the first build."""

import hashlib
from pathlib import Path
import shutil
import tempfile
import urllib.request


ASSETS = Path(__file__).resolve().parent / "app/src/main/assets/veil"
MODEL = ASSETS / "model.int8.onnx"
URL = (
    "https://huggingface.co/1T/veil-pii-ko-lite/resolve/"
    "a8343030ef774ad78d6f0481a6877a971cef759d/model.int8.onnx"
)
SHA256 = "35f8fd66a328b32b67b79f93a4c29d790dddaa8f094a165efc095ef5e312194d"


def verify(path):
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    if digest.hexdigest() != SHA256:
        raise ValueError(f"Unexpected model checksum: {path.name}")


def main():
    if MODEL.exists():
        verify(MODEL)
    else:
        temporary = None
        try:
            with tempfile.NamedTemporaryFile(dir=ASSETS, suffix=".part", delete=False) as output:
                temporary = Path(output.name)
                with urllib.request.urlopen(URL, timeout=90) as source:
                    shutil.copyfileobj(source, output, length=1024 * 1024)
            verify(temporary)
            temporary.replace(MODEL)
        finally:
            if temporary is not None:
                temporary.unlink(missing_ok=True)
    print("Veil model verified.")


if __name__ == "__main__":
    main()
