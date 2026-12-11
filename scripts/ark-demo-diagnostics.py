"""Summarize only the synthetic simulator's Ark log. Never export raw log lines."""
import json
import os
from pathlib import Path
import re
import stat
import sys

LIMIT = 65536

def summarize(container):
    result = {"state": "unavailable", "bytesExamined": 0, "markers": []}
    flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
    try:
        fd = os.open(container, flags)
        try:
            for part in ("Library", "Application Support", "ark", "demo"):
                child = os.open(part, flags, dir_fd=fd)
                os.close(fd)
                fd = child
            log = os.open("debug.log", os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=fd)
            with os.fdopen(log, "rb") as stream:
                info = os.fstat(stream.fileno())
                if not stat.S_ISREG(info.st_mode):
                    return result
                stream.seek(max(0, info.st_size - LIMIT))
                tail = stream.read(LIMIT).lower()
        finally:
            os.close(fd)
    except OSError:
        return result
    # These are text markers, not conclusions about a service or a request.
    patterns = {"gateway-timeout": rb"\bgateway timeout\b", "http-504": rb"\b(?:http(?:/\d(?:\.\d)?)?|status(?: code)?)[: =]+504\b",
                "timeout": rb"\b(?:timeout|timed out)\b", "connection-refused": rb"\bconnection refused\b",
                "dns": rb"\bdns\b", "tls": rb"\btls\b"}
    result.update(state="read", bytesExamined=len(tail), markers=[k for k,v in patterns.items() if re.search(v,tail)])
    return result

if __name__ == "__main__":
    print(json.dumps(summarize(Path(sys.argv[1])), sort_keys=True))
