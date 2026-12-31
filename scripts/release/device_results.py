"""Audit final API 36 results, allowing only opt-in screenshot fixtures to skip."""
from pathlib import Path
import xml.etree.ElementTree as ET

REQUIRED = {
    "com.hebi.gallipick.ui.ToolRecoveryTest#errorLight",
    "com.hebi.gallipick.ui.ToolRecoveryTest#errorDark",
    "com.hebi.gallipick.MediaIntegrationTest#exactScanAndLastCopyValidation",
    "com.hebi.gallipick.MediaIntegrationTest#protectionSurvivesRefreshAndCacheClear",
}


# NativeScreenCaptureTest guards only these four with explicit capture-profile assumptions.
CAPTURE_ONLY = {
    "com.hebi.gallipick.NativeScreenCaptureTest#captureDuplicateAccessRequired": "captureProfile=duplicate-access",
    "com.hebi.gallipick.NativeScreenCaptureTest#captureSecretCloudSettingsAndOverview": "captureProfile=secret-cloud-settings",
    "com.hebi.gallipick.NativeScreenCaptureTest#captureRefinedSettingsWithLargeText": "captureProfile=refined-settings",
    "com.hebi.gallipick.NativeScreenCaptureTest#captureBillingPlanSelection": "captureBillingSelection=true",
}


def check(folder):
    reports = sorted(folder.rglob("TEST-*.xml"))
    if not reports:
        raise ValueError("No device test XML files")
    passed = set()
    for path in reports:
        root = ET.parse(path).getroot()
        cases = root.findall(".//testcase")
        if not cases or int(root.get("tests", len(cases))) != len(cases):
            raise ValueError(f"Missing or inconsistent test count in {path.name}")
        if any(int(root.get(k, "0")) for k in ("failures", "errors", "disabled")):
            raise ValueError(f"Unsuccessful cases in {path.name}")
        skipped = sum(case.find("skipped") is not None for case in cases)
        if int(root.get("skipped", skipped)) != skipped:
            raise ValueError(f"Unexplained skipped count in {path.name}")
        for case in cases:
            name = case.attrib["classname"] + "#" + case.attrib["name"]
            if any(case.find(k) is not None for k in ("error", "failure")):
                raise ValueError("Failed test " + name)
            if case.find("skipped") is not None:
                if name not in CAPTURE_ONLY:
                    raise ValueError("Unexpected skipped test " + name)
                print(f"Excluded opt-in screenshot {name}, requires {CAPTURE_ONLY[name]}")
                continue
            passed.add(name)
    if REQUIRED - passed:
        raise ValueError("Missing tests " + ", ".join(sorted(REQUIRED - passed)))
    print(f"Verified {len(passed)} distinct passing tests in {len(reports)} reports")


if __name__ == "__main__":
    check(Path("app/build/outputs/androidTest-results/connected/debug"))
