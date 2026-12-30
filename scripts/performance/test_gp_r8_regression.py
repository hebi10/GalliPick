from copy import deepcopy
from unittest import TestCase
from unittest.mock import call, patch

from gp_r8_regression import (
    PHOTO_A, PHOTO_B, PHOTO_C, VIDEO, VIDEO_THUMBNAIL, DUPLICATE_WORKER, OCR_WORKER,
    verify_baseline, verify_upgrade, verify_final, verify_original_files, active_video_position, run_ocr, PACKAGE,
)


def baseline():
    expected = {PHOTO_A: "same", PHOTO_B: "same", VIDEO: "video"}
    return {
        "schema_version": 8,
        "media": {name: "uri:" + name for name in expected},
        "protected": ["uri:" + PHOTO_A],
        "hashes": {name: digest for name, digest in expected.items() if name != VIDEO},
        "ocr": {},
        "scan_phase": ("COMPLETE",),
        "ocr_phase": None,
        "work": [("old", DUPLICATE_WORKER, 2)],
    }, expected


class RegressionEvidenceTest(TestCase):
    def test_ocr_benchmark_selects_the_ocr_scope_and_confirms_device_analysis(self):
        with patch('gp_r8_regression.tap', side_effect=lambda *labels, **_: labels[0]) as tap, \
                patch('gp_r8_regression.wait_label') as wait_label, patch('gp_r8_regression.time.sleep'):
            run_ocr()
        self.assertEqual(tap.call_args_list, [
            call('파일'), call('파일 검색'), call('검색 범위 변경', '사진 속 글자'), call('사진 속 글자'),
            call('파일 검색 닫기'), call('사진 글자 분석 시작', '미분석 사진 글자 분석', '미분석·실패 사진 다시 분석', enabled=True),
            call('기기에서 읽기', enabled=True),
        ])
        self.assertEqual(wait_label.call_args_list, [
            call('파일 조건 선택'), call('기기에서 글자 읽기'), call('글자 분석 완료', seconds=120),
        ])

    def test_video_requires_the_full_screen_gallery_and_enabled_playback_with_positive_progress(self):
        def node(text, enabled="true", package=PACKAGE):
            return f'<node package="{package}" text="{text}" enabled="{enabled}" bounds="[0,0][20,30]" />'
        thumbnail = (f'<node package="{PACKAGE}" checkable="true" checked="true">'
                     f'<node package="{PACKAGE}" content-desc="{VIDEO_THUMBNAIL}" /></node>')
        valid = thumbnail + node("뒤로") + node("세부정보") + node("일시정지") + node("0:02 / 0:20")
        self.assertEqual(active_video_position("<hierarchy>" + valid + "</hierarchy>"), 2)
        for invalid in (valid.replace(VIDEO, "other.mp4"), valid.replace("일시정지", "재생"),
                        valid.replace('checked="true"', 'checked="false"'),
                        valid.replace(node("뒤로") + node("세부정보"), node("미리보기 닫기")),
                        valid.replace(node("세부정보"), ""),
                        valid.replace("0:02 / 0:20", "0:00 / 0:20"),
                        valid.replace("0:02 / 0:20", "0:20 / 0:20"),
                        valid.replace("0:02 / 0:20", "0:02 / 0:03"),
                        valid.replace(node("일시정지"), node("일시정지", enabled="false")),
                        valid.replace(node("0:02 / 0:20"), node("0:02 / 0:20", package="android"))):
            with self.subTest(invalid=invalid):
                self.assertIsNone(active_video_position("<hierarchy>" + invalid + "</hierarchy>"))

    def test_baseline_requires_real_hashes_and_protection(self):
        state, expected = baseline()
        verify_baseline(state, expected)
        for field, value in (("protected", []), ("hashes", {}), ("work", []), ("scan_phase", ("FAILED",))):
            altered = dict(state, **{field: value})
            with self.subTest(field=field), self.assertRaises(ValueError):
                verify_baseline(altered, expected)

    def test_singleton_video_is_not_a_duplicate_candidate_but_original_is_checked(self):
        state, expected = baseline()
        verify_baseline(state, expected)
        with self.assertRaisesRegex(ValueError, "singleton video"):
            verify_baseline(dict(state, hashes=expected.copy()), expected)
        remote = {name: "/fixture/" + name for name in expected}
        with patch("gp_r8_regression.adb", side_effect=["same  photo-a", "same  photo-b", "video  clip"]) as command:
            verify_original_files(remote, expected)
            self.assertEqual(command.call_count, 3)
        with patch("gp_r8_regression.adb", side_effect=["same  photo-a", "same  photo-b", "changed  clip"]):
            with self.assertRaisesRegex(ValueError, "Synthetic original was changed"):
                verify_original_files(remote, expected)

    def test_upgrade_rejects_reset_settings_or_lost_protection_cache_and_work(self):
        state, _ = baseline()
        prefs = {"file_list_view": "true"}
        verify_upgrade(state, deepcopy(state), prefs, prefs)
        for field, value in (("schema_version", 9), ("media", {}), ("protected", []), ("hashes", {}), ("work", [])):
            altered = dict(state, **{field: value})
            with self.subTest(field=field), self.assertRaises(ValueError):
                verify_upgrade(state, altered, prefs, prefs)
        with self.assertRaises(ValueError):
            verify_upgrade(state, state, prefs, {"file_list_view": "false"})

    def test_final_requires_new_worker_and_both_scripts_and_unchanged_bytes(self):
        before, expected = baseline()
        expected[PHOTO_C] = "same"
        after = deepcopy(before)
        after["hashes"] = {name: digest for name, digest in expected.items() if name != VIDEO}
        after["media"][PHOTO_C] = "uri:" + PHOTO_C
        after["ocr_phase"] = ("COMPLETE",)
        after["work"] += [("new", DUPLICATE_WORKER, 2), ("ocr", OCR_WORKER, 2)]
        after["ocr"] = {name: ("SUCCESS", "RECEIPT 2026 서울 여행") for name in (PHOTO_A, PHOTO_B, PHOTO_C)}
        verify_final(before, after, expected)
        for field, value in (("work", before["work"]), ("ocr", {}), ("hashes", {}), ("protected", [])):
            with self.subTest(field=field), self.assertRaises(ValueError):
                verify_final(before, dict(after, **{field: value}), expected)
        after["ocr"][PHOTO_A] = ("SUCCESS", "RECEIPT 2026")
        with self.assertRaisesRegex(ValueError, "bilingual OCR"):
            verify_final(before, after, expected)
