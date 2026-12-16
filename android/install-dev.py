#!/usr/bin/env python3
"""Install a single Brink dev build on the selected phone and compile its profile."""
import fcntl
import os
from pathlib import Path
import subprocess
import sys

os.chdir(Path(__file__).resolve().parent)
serial = os.environ.get("ANDROID_SERIAL")
if not serial:
    sys.exit("Set ANDROID_SERIAL to the phone serial shown by adb devices.")

common = Path(subprocess.check_output(["git", "rev-parse", "--git-common-dir"], text=True).strip())
with (common / "brink-install.lock").open("a") as lock:
    try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError:
        sys.exit("A Brink install is already running. Skipping this request.")
    adb = ["adb", "-s", serial]
    subprocess.run(adb + ["get-state"], check=True)
    subprocess.run(["./gradlew", ":app:installDev", f"-Pandroid.injected.device.serial={serial}"], check=True)
    subprocess.run(adb + ["shell", "am", "broadcast", "-a", "androidx.profileinstaller.action.INSTALL_PROFILE",
                          "-n", "club.cred.brink/androidx.profileinstaller.ProfileInstallReceiver"], check=True)
    subprocess.run(adb + ["shell", "cmd", "package", "compile", "-f", "-m", "speed-profile", "club.cred.brink"], check=True)
