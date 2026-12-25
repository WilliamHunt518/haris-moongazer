#!/usr/bin/env python3
"""Prints where Java 21 or newer is, which HARIS needs, or says that there is none. A computer can have several: JAVA_HOME's
is tried first, then the one on the PATH, then those that Gradle has downloaded for the build."""
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

NEEDED = 21


def version(java):
    try:
        said = subprocess.run([java, "-version"], capture_output=True, text=True, timeout=30).stderr
    except (OSError, subprocess.SubprocessError):
        return None
    found = re.search(r'version "(?:1\.)?(\d+)', said)
    return int(found.group(1)) if found else None


def find_java():
    name = "java.exe" if os.name == "nt" else "java"
    home, path = os.environ.get("JAVA_HOME"), shutil.which("java")
    gradle = Path(os.environ.get("GRADLE_USER_HOME") or Path.home() / ".gradle") / "jdks"
    places = [str(Path(home) / "bin" / name)] if home else []
    places += [path] if path else []
    places += [str(p) for depth in ("*", "*/*", "*/*/*", "*/*/*/*") for p in sorted(gradle.glob(depth + "/bin/" + name))]
    seen = []
    for java in dict.fromkeys(places):
        v = version(java)
        if v and v >= NEEDED:
            return java
        seen.append("%s is %s" % (java, "Java %d" % v if v else "not one that runs"))
    sys.exit("HARIS needs Java %d or newer, and none was found (%s). Install one, or set JAVA_HOME to it." % (NEEDED, "; ".join(seen) or "there is no Java at all"))


if __name__ == "__main__":
    print(find_java())
