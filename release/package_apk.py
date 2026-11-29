import shutil
import sys
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile

out = Path(sys.argv[1])
shutil.copyfile(out / "resources.apk", out / "unsigned.apk")
with ZipFile(out / "unsigned.apk", "a", ZIP_DEFLATED, compresslevel=3) as apk:
    for dex in sorted((out / "dex").glob("classes*.dex")):
        apk.writestr(dex.name, dex.read_bytes())
    with ZipFile("vendor/sherpa-onnx-2.0.3.aar") as native:
        for name in native.namelist():
            if name.startswith("jni/arm64-v8a/") and name.endswith(".so"):
                apk.writestr("lib/" + name[4:], native.read(name))
