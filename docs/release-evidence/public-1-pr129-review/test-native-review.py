"""Negative controls on copies of the authenticated archived CI evidence."""
import io
import importlib.util
import sys
import zipfile
from pathlib import Path

spec = importlib.util.spec_from_file_location("review", Path(__file__).with_name("verify-native-review.py"))
m = importlib.util.module_from_spec(spec)
spec.loader.exec_module(m)

def reject(label, fn, expected):
    try:
        fn()
    except ValueError as e:
        if expected not in str(e):
            raise
        print("PASS", label)
    else:
        raise AssertionError("accepted: " + label)

def replace_member(raw, name, data):
    out = io.BytesIO()
    with zipfile.ZipFile(io.BytesIO(raw)) as src, zipfile.ZipFile(out, "w") as dst:
        for n in src.namelist():
            dst.writestr(n, data if n == name else src.read(n))
    return out.getvalue()

with zipfile.ZipFile(sys.argv[1]) as archive:
    reports = archive.read("reports.zip")
    screenshots = archive.read("screenshots.zip")
    release = archive.read("release-build-log.zip")
    lines = m.log_lines(archive.read("job.log"))
    required = m.json_read(Path(__file__).with_name("required-migrations.json").read_bytes())
    reject("unknown migration substituted", lambda: m.migration_results(
        reports, required[:-1] + ["com.example.UnknownTest.fake[iosX64]"]), "required migration missing")
    reject("missing migration requirement", lambda: m.migration_results(reports, required[:-1]), "legacy migration requirements")
    first_launch = next(i for i, line in enumerate(lines) if line.startswith("com.kilombino.kilowallet: "))
    reject("missing bundle launch", lambda: m.visual_results(screenshots,
        lines[:first_launch] + lines[first_launch+1:]), "screenshot without bundle launch")
    first_capture = next(i for i, line in enumerate(lines) if line.startswith("Wrote screenshot to: "))
    reject("missing screenshot capture", lambda: m.visual_results(screenshots,
        lines[:first_capture] + lines[first_capture+1:]), "unpaired screenshot launch")
    reject("wrong Xcode", lambda: m.compiler_results(release,
        ["Xcode 26.2" if line == "Xcode 26.3" else line for line in lines]), "missing compiler")
    reject("no interrupted import result", lambda: m.compiler_results(release,
        [line for line in lines if not line.startswith("PASS: interrupted stage removed")]), "migration control")
    with zipfile.ZipFile(io.BytesIO(release)) as z:
        raw = z.read("xcodebuild-release.log")
    reject("simulator instead of device", lambda: m.compiler_results(replace_member(release,
        "xcodebuild-release.log", raw.replace(b"-target arm64-apple-ios16.0 ", b"-target arm64-apple-ios16.0-simulator ")),
        lines), "wrong device target")
    reject("failed release build", lambda: m.compiler_results(replace_member(release,
        "xcodebuild-release.log", raw.replace(b"** BUILD SUCCEEDED **", b"** BUILD FAILED **")), lines), "device build failed")
    reject("unexpected signing invocation", lambda: m.compiler_results(replace_member(release,
        "xcodebuild-release.log", raw + b"\nCodeSign fixture\n"), lines), "unexpected signing")
