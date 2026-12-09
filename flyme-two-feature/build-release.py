from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

project = Path(__file__).resolve().parent
apk = project / "app/build/outputs/apk/debug/app-debug.apk"
module = project / "module"

if not apk.is_file():
    raise SystemExit("APK not found. Run ./gradlew :app:assembleDebug first.")

version = next(
    line.split("=", 1)[1]
    for line in (module / "module.prop").read_text(encoding="utf-8").splitlines()
    if line.startswith("version=")
)
output = project / "dist" / f"flyme-two-features-{version}-ksu-magisk.zip"
output.parent.mkdir(exist_ok=True)

with ZipFile(output, "w", compression=ZIP_DEFLATED) as bundle:
    for source in (module / "README.txt", apk, module / "module.prop", module / "service.sh"):
        entry = ZipInfo(source.name)
        entry.create_system = 3
        entry.compress_type = ZIP_DEFLATED
        mode = 0o100755 if source.suffix == ".sh" else 0o100644
        entry.external_attr = mode << 16
        bundle.writestr(entry, source.read_bytes(), compresslevel=9)

print(output)
