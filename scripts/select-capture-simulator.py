"""Select a capture simulator from simctl JSON. Explicit CI pins fail closed."""
import json
import os
import sys

def select(devices, runtime=None, model=None):
    if bool(runtime) != bool(model):
        raise ValueError("Capture runtime and model must both be specified")
    if runtime:
        matches = [
            x for x in devices.get(runtime, [])
            if x.get("name") == model and x.get("isAvailable") is True
            and x.get("udid")
        ]
        if len(matches) != 1:
            raise ValueError("Expected exactly one available pinned capture simulator")
        return runtime, model, matches[0]["udid"]
    best = None
    for rt, entries in devices.items():
        if "iOS" not in rt:
            continue
        for x in entries:
            name = x["name"]
            if name.startswith("iPhone") and "Pro Max" not in name and "SE" not in name:
                best = (rt, name, x["udid"])
    if best is None:
        raise ValueError("No eligible capture simulator")
    return best

if __name__ == "__main__":
    try:
        runtime, name, udid = select(json.load(sys.stdin)["devices"],
                                     os.environ.get("KW_CAPTURE_RUNTIME"),
                                     os.environ.get("KW_CAPTURE_MODEL"))
    except (ValueError, KeyError, TypeError) as e:
        raise SystemExit(str(e))
    print(udid)
    print(runtime, name, file=sys.stderr)
