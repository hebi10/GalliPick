"""Compare isolated Play Cloud APKs on a disposable, rooted Android emulator."""

import hashlib
import json
from pathlib import Path, PurePosixPath
import re
import statistics
import subprocess
import time
from xml.etree import ElementTree


ROOT = Path(__file__).resolve().parents[2]
OUTPUT = ROOT / "build" / "gp-device"
PACKAGE = "com.hebi.gallipick.benchmark"
ACTIVITY = "com.hebi.gallipick.MainActivity"
UI_DUMP = "/data/local/tmp/gallipick-benchmark-window.xml"
STARTUP_SAMPLES = 5
# Android Intent.FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_CLEAR_TASK.
RESTART_TASK_FLAGS = "0x10008000"


def adb(*args, timeout=180):
    result = subprocess.run(
        ["adb", *args], check=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
        encoding="utf-8", timeout=timeout,
    )
    return result.stdout.strip()


def is_adb_disconnect(error):
    message = (error.stdout or "").lower()
    return (
        "closed" in message
        or "device offline" in message
        or "no devices/emulators found" in message
        or "device not found" in message
        or re.search(r"device ['\"][^'\"]+['\"] not found", message) is not None
    )


def ensure_rooted_emulator():
    # Restarting adbd may close the root command before it can report success.
    for attempt in range(3):
        try:
            adb("wait-for-device", timeout=15)
            if adb("shell", "id", "-u", timeout=15) == "0":
                return
            try:
                adb("root", timeout=15)
            except subprocess.CalledProcessError as error:
                if not is_adb_disconnect(error):
                    raise
            adb("wait-for-device", timeout=15)
            if adb("shell", "id", "-u", timeout=15) == "0":
                return
        except subprocess.CalledProcessError as error:
            if not is_adb_disconnect(error):
                raise
        except subprocess.TimeoutExpired:
            pass
        if attempt < 2:
            print("Waiting for rooted emulator ADB connection", flush=True)
            time.sleep(2)
    raise ValueError("Installed storage measurement requires a rooted emulator after 3 attempts.")


def prepare_interactive_emulator():
    """Configure the disposable emulator screen after the root ADB restart."""
    if adb("shell", "getprop", "ro.kernel.qemu", timeout=15) != "1" or adb("shell", "id", "-u", timeout=15) != "0":
        raise ValueError("Interactive setup requires the disposable rooted emulator.")
    adb("shell", "svc", "power", "stayon", "true", timeout=15)
    adb("shell", "locksettings", "set-disabled", "true", timeout=15)
    if adb("shell", "locksettings", "get-disabled", timeout=15) != "true":
        raise ValueError("The disposable emulator lock screen could not be disabled.")
    adb("shell", "input", "keyevent", "KEYCODE_WAKEUP", timeout=15)
    adb("shell", "wm", "dismiss-keyguard", timeout=15)
    print("Disposable emulator screen configured after ADB root.", flush=True)


def startup_time(output, expected_state):
    fields = dict(re.findall(r"(?m)^(Status|LaunchState|Activity|TotalTime):[ \t]*([^\r\n]+)$", output))
    activity = fields.get("Activity")
    time_ms = fields.get("TotalTime", "")
    if (
        fields.get("Status") != "ok"
        or fields.get("LaunchState") != expected_state
        or activity != f"{PACKAGE}/{ACTIVITY}"
        or not time_ms.isdecimal()
        or int(time_ms) <= 0
    ):
        raise ValueError(f"Expected a successful {expected_state} launch of {PACKAGE}. Android reported:\n{output}")
    return int(time_ms)


def launch(expected_state):
    return startup_time(adb(
        "shell", "am", "start", "-W", "-a", "android.intent.action.MAIN",
        "-f", RESTART_TASK_FLAGS, "-n", f"{PACKAGE}/{ACTIVITY}",
    ), expected_state)


def find_control(hierarchy, label, *, enabled=False):
    for node in ElementTree.fromstring(hierarchy).iter("node"):
        if node.get("package") != PACKAGE or label not in (node.get("text"), node.get("content-desc")):
            continue
        if enabled and node.get("enabled") != "true":
            continue
        bounds = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
        if bounds:
            left, top, right, bottom = map(int, bounds.groups())
            if left < right and top < bottom:
                return (left + right) // 2, (top + bottom) // 2
    return None


def startup_anr_action(hierarchy):
    """Only allow the two external emulator dialogs captured during untimed setup."""
    nodes = list(ElementTree.fromstring(hierarchy).iter("node"))
    titles = [node.get("text") for node in nodes if node.get("package") == "android"
              and node.get("resource-id") == "android:id/alertTitle"]
    if titles == ["Quickstep isn't responding"]:
        owner, action, label = "com.android.launcher3", "android:id/aerr_close", "Close app"
    elif titles == ["System UI isn't responding"]:
        owner, action, label = "com.android.systemui", "android:id/aerr_wait", "Wait"
    else:
        return None
    buttons = [node for node in nodes if node.get("package") == "android"
               and node.get("resource-id") == action and node.get("text") == label
               and node.get("enabled") == "true" and node.get("clickable") == "true"]
    if len(buttons) != 1:
        return None
    bounds = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", buttons[0].get("bounds", ""))
    if bounds:
        left, top, right, bottom = map(int, bounds.groups())
        if left < right and top < bottom:
            return owner, ((left + right) // 2, (top + bottom) // 2)
    return None


def recover_startup_anr(hierarchy):
    action = startup_anr_action(hierarchy)
    if action is None:
        return False
    owner, point = action
    # Verify the ANR owner and resumed activity before touching the emulator.
    if adb("shell", "getprop", "ro.kernel.qemu", timeout=10) != "1" or adb("shell", "id", "-u", timeout=10) != "0":
        return False
    focus = adb("shell", "dumpsys", "window", timeout=15)
    windows = re.findall(r"(?m)^\s*mCurrentFocus=(.*)$", focus)
    apps = re.findall(r"(?m)^\s*mFocusedApp=(.*)$", focus)
    expected_window = r"Window\{[^}\r\n]* Application Not Responding: " + re.escape(owner) + r"\}"
    if not windows or not re.fullmatch(expected_window, windows[-1].strip()):
        return False
    if not apps or not re.search(rf"(?:^|\s){re.escape(PACKAGE + '/' + ACTIVITY)}(?:\s|}})", apps[-1]):
        return False
    activity = adb("shell", "dumpsys", "activity", "activities", timeout=15)
    resumed = re.findall(r"(?m)^\s*topResumedActivity=(.*)$", activity)
    if not resumed or not re.search(rf"(?:^|\s){re.escape(PACKAGE + '/' + ACTIVITY)}(?:\s|}})", resumed[-1]):
        return False
    print(f"Recovering confirmed external {owner} ANR once during untimed initial smoke; GalliPick must still pass every check.", flush=True)
    adb("shell", "input", "tap", str(point[0]), str(point[1]), timeout=10)
    return True


def wait_for_control(label, *, recover_startup=False):
    deadline = time.monotonic() + 60
    last_hierarchy = None
    last_error = None
    recovered_startup = False
    while time.monotonic() < deadline:
        try:
            adb("shell", "rm", "-f", UI_DUMP, timeout=10)
            adb("shell", "uiautomator", "dump", UI_DUMP, timeout=15)
            last_hierarchy = adb("shell", "cat", UI_DUMP, timeout=10)
            point = find_control(last_hierarchy, label)
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired, ElementTree.ParseError) as error:
            last_error = type(error).__name__
            last_hierarchy = None
            point = None
        if point is not None:
            return point
        if recover_startup and not recovered_startup and last_hierarchy is not None:
            try:
                if recover_startup_anr(last_hierarchy):
                    recovered_startup = True
                    deadline = max(deadline, time.monotonic() + 25)
            except (subprocess.CalledProcessError, subprocess.TimeoutExpired, ElementTree.ParseError) as error:
                last_error = type(error).__name__
        time.sleep(0.4)
    capture_ui_failure(f"Missing control {label!r}", last_hierarchy, last_error)
    raise ValueError(f"The benchmark app did not display {label!r}.")


def capture_ui_failure(reason, hierarchy=None, last_error=None):
    """Capture only the disposable CI emulator before uninstalling the test app."""
    print(f"Benchmark UI failure: {reason}; last automation error: {last_error}", flush=True)
    try:
        if adb("shell", "getprop", "ro.kernel.qemu", timeout=10) != "1":
            return
        directory = OUTPUT / "ui-failure"
        directory.mkdir(parents=True, exist_ok=True)
        if hierarchy:
            (directory / "hierarchy.xml").write_text(hierarchy, encoding="utf-8")
            try:
                labels = sorted({(node.get("package") or "", node.get("text") or node.get("content-desc") or "")
                                 for node in ElementTree.fromstring(hierarchy).iter("node")})
                print(f"Visible UI labels: {labels[:60]!r}", flush=True)
            except ElementTree.ParseError:
                pass
        for name, command in (
            ("window.txt", ("shell", "dumpsys", "window")),
            ("activity.txt", ("shell", "dumpsys", "activity", "activities")),
            ("crash.txt", ("logcat", "-d", "-b", "crash", "-t", "80")),
        ):
            try:
                output = adb(*command, timeout=15)
                (directory / name).write_text(output[-200_000:], encoding="utf-8")
                if name == "window.txt":
                    print("\n".join(line.strip() for line in output.splitlines()
                                    if any(key in line for key in ("mCurrentFocus=", "mFocusedApp=", "mKeyguardShowing", "mShowingLockscreen")))[:3000], flush=True)
                elif name == "crash.txt" and output:
                    print("Crash buffer tail:\n" + output[-4000:], flush=True)
            except (OSError, subprocess.CalledProcessError, subprocess.TimeoutExpired):
                pass
        try:
            result = subprocess.run(["adb", "exec-out", "screencap", "-p"], check=True,
                                    stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=15)
            if result.stdout.startswith(b"\x89PNG\r\n\x1a\n"):
                (directory / "screen.png").write_bytes(result.stdout)
        except (OSError, subprocess.CalledProcessError, subprocess.TimeoutExpired):
            pass
    except (OSError, subprocess.CalledProcessError, subprocess.TimeoutExpired) as error:
        print(f"Could not collect UI diagnostics: {type(error).__name__}", flush=True)


def smoke_test():
    # Recovery is permitted only here, never for a timed launch or an app ANR.
    wait_for_control("갤러리픽", recover_startup=True)
    for label in ("파일", "파일 조건 선택", "필터 닫기"):
        x, y = wait_for_control(label)
        adb("shell", "input", "tap", str(x), str(y))
    wait_for_control("파일 조건 선택")


def benchmark_installed():
    return f"package:{PACKAGE}" in adb("shell", "pm", "list", "packages", PACKAGE).splitlines()


def installed_code_path():
    installed = re.fullmatch(r"package:(/data/app/[\w./~+=-]+/base\.apk)", adb("shell", "pm", "path", PACKAGE))
    if not installed:
        raise ValueError("Expected the benchmark package to contain exactly one installed APK.")
    return str(PurePosixPath(installed[1]).parent)


def storage_kib(code):
    data = f"/data/user/0/{PACKAGE}"
    metrics = {}
    for name, path in (("code", code), ("credential_encrypted_app_data", data)):
        size = re.fullmatch(rf"(\d+)[ \t]+{re.escape(path)}", adb("shell", "du", "-sk", path))
        if not size:
            raise ValueError(f"Could not measure the installed {name} directory.")
        metrics[name] = int(size[1])
    return metrics


def measure(apk):
    print(f"Measuring {apk.stem}", flush=True)
    adb("install", "--no-incremental", "-g", str(apk))
    try:
        code = installed_code_path()
        # Exercise first-run setup before timing repeated app launches.
        launch("COLD")
        smoke_test()
        adb("shell", "am", "force-stop", PACKAGE)
        installed = storage_kib(code)
        cold = []
        warm = []
        for _ in range(STARTUP_SAMPLES):
            adb("shell", "am", "force-stop", PACKAGE)
            cold.append(launch("COLD"))
            pid = adb("shell", "pidof", PACKAGE)
            warm.append(launch("WARM"))
            if pid != adb("shell", "pidof", PACKAGE):
                raise ValueError("The benchmark app process changed during a warm start.")
    finally:
        if benchmark_installed():
            adb("uninstall", PACKAGE)
            if benchmark_installed():
                raise ValueError("Could not remove the isolated benchmark app.")
    return {
        "mode": apk.stem,
        "apk_sha256": hashlib.sha256(apk.read_bytes()).hexdigest(),
        "installed_kib": installed,
        "startup_ms": {
            "cold": {"samples": cold, "median": statistics.median(cold)},
            "warm": {"samples": warm, "median": statistics.median(warm)},
        },
        "home_files_filter_smoke": "passed",
    }


def main():
    if adb("shell", "getprop", "ro.kernel.qemu") != "1":
        raise ValueError("Run this benchmark on a disposable Android emulator.")
    if benchmark_installed():
        raise ValueError("Use a disposable emulator without the benchmark app already installed.")
    ensure_rooted_emulator()
    prepare_interactive_emulator()

    report = {
        "source_commit": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip(),
        "android_api_level": int(adb("shell", "getprop", "ro.build.version.sdk")),
        "android_build_fingerprint": adb("shell", "getprop", "ro.build.fingerprint"),
        "profile": "playCloud",
        "startup_metric": "am start -W TotalTime",
        "measurements": [],
    }
    try:
        for mode in ("baseline", "r8"):
            report["measurements"].append(measure(OUTPUT / f"{mode}.apk"))
    finally:
        adb("shell", "rm", "-f", UI_DUMP)
    (OUTPUT / "metrics.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as error:
        raise SystemExit(error.stdout or str(error)) from None
    except (OSError, ValueError, subprocess.TimeoutExpired) as error:
        raise SystemExit(str(error)) from None
