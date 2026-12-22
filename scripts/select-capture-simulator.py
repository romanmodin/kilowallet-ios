"""Select a capture simulator from simctl JSON. Explicit CI pins fail closed."""
import json
import os
import sys
import uuid

def select(devices, runtime=None, model=None, device_type=None, udid=None):
    if bool(device_type) != bool(udid):
        raise ValueError("Capture device type and UDID must both be specified")
    if udid and not (runtime and model):
        raise ValueError("Created capture requires pinned runtime and model")
    if udid:
        if str(uuid.UUID(udid)).upper() != udid.upper():
            raise ValueError("Invalid capture UUID")
    if bool(runtime) != bool(model):
        raise ValueError("Capture runtime and model must both be specified")
    if runtime:
        matches = [
            x for x in devices.get(runtime, [])
            if x.get("name") == model and x.get("isAvailable") is True
            and x.get("udid")
            and (not udid or (x["udid"] == udid and x.get("deviceTypeIdentifier") == device_type))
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
                                     os.environ.get("KW_CAPTURE_MODEL"),
                                     os.environ.get("KW_CAPTURE_DEVICE_TYPE"),
                                     os.environ.get("KW_CAPTURE_UDID"))
    except (ValueError, KeyError, TypeError) as e:
        raise SystemExit(str(e))
    print(udid)
    print(runtime, name, file=sys.stderr)
