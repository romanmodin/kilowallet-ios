"""Bound a best-effort simulator diagnostic and its local child processes."""
import os
import signal
import subprocess
import sys


def run(seconds, argv):
    if seconds <= 0 or not argv:
        raise ValueError("expected a positive timeout and a command")
    with subprocess.Popen(argv, start_new_session=True) as child:
        try:
            status = child.wait(timeout=seconds)
        except subprocess.TimeoutExpired:
            # simctl/log can spawn helpers. Signal only the group we created.
            try:
                os.killpg(child.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
            child.wait()
            print(f"Simulator diagnostic exceeded {seconds}s: {os.path.basename(argv[0])}", file=sys.stderr)
            return 124
    return status if status >= 0 else 128 - status


if __name__ == "__main__":
    sys.exit(run(int(sys.argv[1]), sys.argv[2:]))
