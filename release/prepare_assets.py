import hashlib
import shutil
import sys
import tarfile
import unicodedata
from pathlib import Path

root = Path("vendor")
pins = {
    "sherpa-onnx-2.0.3.aar": "4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50",
    "kotlin-stdlib-2.4.0.jar": "ccb14ff83fabcb11458b798dbc9824748ccdffeec79c9aba789e6ed1cda86b1c",
    "r8-9.1.57.jar": "2c21870df0294bba3d5597a3de8f79e385650ea309d6dc55ffbeaa700bad18a5",
    "german-words.txt": "20095928ca70974fb5d86e44f10181cee16e2831b0d4b1a4ddd12c261aebc5e9",
    "dictionary-en-4.0.0.tgz": "160cba5e6c0230d43d70b0c929e498566ff2c3c4bcf840318d98ce28e31ee756",

}
for name, expected in pins.items():
    with (root / name).open("rb") as f:
        if hashlib.file_digest(f, "sha256").hexdigest() != expected:
            raise SystemExit(f"Unexpected SHA-256: {name}")

out = Path(sys.argv[1])
notices = "ONNXRuntime-ThirdPartyNotices.txt"
if not (Path("app/src/main/assets") / notices).is_file():
    with (root / notices).open("rb") as source:
        if hashlib.file_digest(source, "sha256").hexdigest() != "e9e90971a8e75a9a8ac0c6412e29c1202d079998389915aa485f46c816c3b4cc":
            raise SystemExit("Unexpected SHA-256: ONNX Runtime third-party notices")
    shutil.copyfile(root / notices, out / notices)


def write_word_index(path, words):
    spellings = {}
    for entry in words:
        word = unicodedata.normalize("NFC", entry.strip())
        if len(word) < 4 or not word.isalpha():
            continue
        key = word.lower().encode("utf-8")
        flags = 1 if word.islower() else 2 if word.istitle() else 0
        if flags:
            spellings[key] = spellings.get(key, 0) | flags
    with path.open("wb") as index:
        for key, flags in sorted(spellings.items()):
            index.write(bytes((ord("0") + flags,)) + key + b"\n")


with (root / "german-words.txt").open(encoding="utf-8") as words:
    write_word_index(out / "proofread-de.txt", words)
with tarfile.open(root / "dictionary-en-4.0.0.tgz", "r:gz") as archive:
    dictionary = archive.extractfile("package/index.dic").read().decode("utf-8")
    write_word_index(out / "proofread-en.txt", (line.split("/", 1)[0].split()[0]
            for line in dictionary.splitlines()[1:] if line.strip()))
