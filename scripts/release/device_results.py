"""No skipped tests are currently approved for the final API 36 run."""
from pathlib import Path
import xml.etree.ElementTree as ET

REQUIRED = {
    "com.hebi.gallipick.ui.ToolRecoveryTest#errorLight",
    "com.hebi.gallipick.ui.ToolRecoveryTest#errorDark",
    "com.hebi.gallipick.MediaIntegrationTest#exactScanAndLastCopyValidation",
    "com.hebi.gallipick.MediaIntegrationTest#protectionSurvivesRefreshAndCacheClear",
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
        if any(int(root.get(k, "0")) for k in ("failures", "errors", "skipped", "disabled")):
            raise ValueError(f"Unsuccessful or skipped cases in {path.name}")
        for case in cases:
            name = case.attrib["classname"] + "#" + case.attrib["name"]
            if any(case.find(k) is not None for k in ("error", "failure", "skipped")):
                raise ValueError("Failed or skipped test " + name)
            passed.add(name)
    if REQUIRED - passed:
        raise ValueError("Missing tests " + ", ".join(sorted(REQUIRED - passed)))
    print(f"Verified {len(passed)} distinct passing tests in {len(reports)} reports")


if __name__ == "__main__":
    check(Path("app/build/outputs/androidTest-results/connected/debug"))
