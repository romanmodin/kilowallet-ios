"""Pre-sign checks at the unsigned producer, before packaging. Not a signer or an approval."""
import pathlib
import plistlib
import re
import sys

def verify(app, number):
    if not re.fullmatch(r"[1-9][0-9]*", number):
        raise ValueError("Invalid reserved build number")
    meta = plistlib.loads((app / "Info.plist").read_bytes())
    expected = {"CFBundleIdentifier": "com.kilombino.kilowallet", "CFBundleVersion": number,
                "CFBundleShortVersionString": "1.0.0", "CFBundleExecutable": "Kilowallet",
                "CFBundlePackageType": "APPL", "DTPlatformName": "iphoneos"}
    for key, value in expected.items():
        if meta.get(key) != value:
            raise ValueError("Unexpected " + key)
    if not (app / "Kilowallet").is_file() or any(app.rglob("embedded.mobileprovision")) or (app / "_CodeSignature").exists():
        raise ValueError("Unexpected app executable, provisioning profile or app signature")

if __name__ == "__main__":
    verify(pathlib.Path(sys.argv[1]), sys.argv[2])
