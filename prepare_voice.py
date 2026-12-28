"""Restore the bundled ASR model from a downloaded public APK. Python 3.9+."""
import hashlib
from pathlib import Path
import sys
import zipfile

ENTRY = "assets/voice/sense-voice/model.int8.onnx"
EXPECTED = "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51"
SIZE = 239233841


def main():
    if len(sys.argv) != 2:
        raise SystemExit("Usage: python prepare_voice.py path/to/release.apk")
    with zipfile.ZipFile(sys.argv[1]) as archive:
        item = archive.getinfo(ENTRY)
        if item.file_size != SIZE:
            raise SystemExit("Unexpected SenseVoiceSmall model size")
        data = archive.read(item)
    if hashlib.sha256(data).hexdigest() != EXPECTED:
        raise SystemExit("SenseVoiceSmall checksum mismatch")
    target = Path(__file__).resolve().parent / "app/src/main" / ENTRY
    if target.exists():
        if hashlib.sha256(target.read_bytes()).hexdigest() != EXPECTED:
            raise SystemExit("Existing model differs. Move it aside before continuing.")
    else:
        with target.open("xb") as dest:
            dest.write(data)
    print("Verified SenseVoiceSmall INT8")


if __name__ == "__main__":
    main()
