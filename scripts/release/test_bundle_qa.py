from pathlib import Path
import re
import tempfile
import unittest
import xml.etree.ElementTree as ET

import bundle_qa
import device_results


class BuildEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.sha = "a" * 40
        self.env = dict(EXPECTED_MAIN_SHA=self.sha, GITHUB_SHA=self.sha, GITHUB_REF="refs/heads/main",
                        GITHUB_REPOSITORY="hebi10/GalliPick", GITHUB_EVENT_NAME="workflow_dispatch")
        self.run = dict(head_sha=self.sha, head_branch="main", event="workflow_dispatch", status="completed",
                        conclusion="success", run_number=7, run_attempt=1, id=11)

    def read(self, path):
        if path.endswith("/git/ref/heads/main"):
            return {"object": {"sha": self.sha}}
        return {"workflow_runs": [self.run]}

    def test_approved_checkout_and_both_checks(self):
        bundle_qa.verify(self.env, self.sha, self.read)
        for sha in ("", "b" * 40):
            with self.assertRaises(ValueError):
                bundle_qa.verify(dict(self.env, EXPECTED_MAIN_SHA=sha), self.sha, self.read)
        with self.assertRaises(ValueError):
            bundle_qa.verify(self.env, self.sha, lambda p: {"object": {"sha": "b" * 40}}
                             if p.endswith("/main") else self.read(p))

    def test_latest_device_failure_cannot_fall_back_to_success(self):
        for conclusion in ("failure", "skipped", None):
            newer = dict(self.run, run_attempt=2, conclusion=conclusion)
            with self.assertRaises(ValueError):
                bundle_qa.verify(self.env, self.sha, lambda p: {"workflow_runs": [self.run, newer]}
                                 if "/device-tests.yml/" in p else self.read(p))

    def test_zero_missing_skipped_malformed_and_complete_xml(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            target = folder / "TEST-api36.xml"
            with self.assertRaises(ValueError):
                device_results.check(folder)
            target.write_text("")
            with self.assertRaises(ET.ParseError):
                device_results.check(folder)
            root = ET.Element("testsuite")
            for name in sorted(device_results.REQUIRED):
                ET.ElementTree(root).write(target)
                with self.assertRaises(ValueError):
                    device_results.check(folder)
                cls, method = name.split("#")
                case = ET.SubElement(root, "testcase", classname=cls, name=method)
            ET.ElementTree(root).write(target)
            device_results.check(folder)
            for outcome in ("skipped", "error", "failure"):
                child = ET.SubElement(case, outcome)
                ET.ElementTree(root).write(target)
                with self.assertRaises(ValueError):
                    device_results.check(folder)
                case.remove(child)

    def test_only_named_capture_assumptions_can_skip(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            path = folder / "TEST-device.xml"
            root = ET.Element("testsuite", skipped=str(len(device_results.CAPTURE_ONLY)))
            for key in sorted(device_results.REQUIRED | set(device_results.CAPTURE_ONLY)):
                cls, method = key.split("#")
                case = ET.SubElement(root, "testcase", classname=cls, name=method)
                if key in device_results.CAPTURE_ONLY:
                    ET.SubElement(case, "skipped")
                    capture = case
            ET.ElementTree(root).write(path)
            device_results.check(folder)
            capture.set("name", "captureUnexpected")
            ET.ElementTree(root).write(path)
            with self.assertRaises(ValueError):
                device_results.check(folder)
            capture.set("name", "captureBillingPlanSelection")
            ET.SubElement(capture, "failure")
            ET.ElementTree(root).write(path)
            with self.assertRaises(ValueError):
                device_results.check(folder)

    def test_focused_classes_trigger_pr_regression(self):
        workflow = Path(__file__).resolve().parents[2] / ".github/workflows/gp-native-capture-regression.yml"
        text = workflow.read_text()
        paths = re.findall(r"^      - '([^']+)'$", text.split("  workflow_dispatch:")[0], re.M)
        selectors = re.search(r"FOCUSED_TESTS: >-\n((?:        [^\n]+\n)+)", text).group(1)
        classes = {s.strip().split("#")[0] for s in selectors.split(",") if s.strip()}
        self.assertIn("com.hebi.gallipick.ui.LargeVideoReviewScreenTest", classes)
        for cls in classes:
            test = Path("app/src/androidTest/java", cls.replace(".", "/") + ".kt")
            self.assertTrue(any(test.match(p) for p in paths), str(test))
        self.assertFalse(any(Path("docs/review.md").match(p) for p in paths))


if __name__ == "__main__":
    unittest.main()
