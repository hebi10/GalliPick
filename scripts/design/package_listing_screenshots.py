#!/usr/bin/env python3
"""Compose the eight Korean Play phone images from genuine Android captures."""

import argparse
from dataclasses import dataclass
from io import BytesIO
import json
from pathlib import Path
import re

from PIL import Image, ImageDraw

from package_store_assets import font, sha256


DIMENSIONS = (1350, 2400)
MAX_IMAGE_BYTES = 8_000_000
PAPER = '#F7F6F2'
INK = '#232923'
SECONDARY = '#44534A'
SAGE = '#315B48'
FRAME = '#D2D8D0'
MARGIN = 108


@dataclass(frozen=True)
class Scene:
    name: str
    title: str
    caption: str
    alt: str


SCENES = (
    Scene('home', '사진과 동영상, 한눈에 정리', '',
          '갤러리픽 홈의 정리 도구와 기기 저장공간. 차콜 베레모 고양이가 폴더를 들고 있습니다.'),
    Scene('gallery-video', '사진과 영상을 편하게 보기', '하단 썸네일에서 다른 파일을 열어요',
          '전체 화면 뷰어에서 바닷가 영상이 재생되며 하단에 다른 사진과 영상 썸네일이 보입니다.'),
    Scene('duplicates', '같은 사진·동영상 모아 보기', '같은 파일을 묶어서 정리 후보를 확인해요',
          '중복 검사 결과에 같은 사진과 영상의 묶음 및 정리 후보가 표시됩니다.'),
    Scene('comparison', '남길 파일은 직접 선택', '영상 사본을 미리 보고 남길 파일을 골라요',
          '중복 동영상을 비교하는 화면에 현재 재생 영상과 남길 파일, 정리 후보가 보입니다.'),
    Scene('date-results', '찍은 날짜로 빠르게 찾기', '촬영일 조건을 적용해 필요한 파일을 찾아요',
          '촬영 날짜 조건이 표시된 파일 탭에 해당 기간의 사진과 영상만 나타납니다.'),
    Scene('large-files', '용량 큰 파일부터 보기', '파일 크기를 보며 정리 순서를 정해요',
          '파일 크기 내림차순 목록에 서로 다른 용량의 파일과 영상 썸네일이 보입니다.'),
    Scene('cloud-library', '사진과 영상은 클라우드에 보관', '구독 시 내 보관함에서 보관한 파일을 확인해요',
          '클라우드 내 보관함에서 보관한 사진과 영상 및 각 썸네일을 확인할 수 있습니다.'),
    Scene('trash-review', '휴지통에 옮기기 전에 확인', '옮길 파일 수와 용량을 확인한 뒤 진행해요',
          '휴지통 이동 확인창에 이동 대상의 개수와 용량, 남김 항목이 보입니다.'),
)


def find_capture(directory: Path, scene: str) -> Path:
    exact = f'{scene}.png'
    prefixed = f'-{exact}'
    matches = [path for path in directory.rglob('*.png')
               if path.name == exact or path.name.endswith(prefixed)]
    if len(matches) != 1:
        raise ValueError(f'Expected one Android capture for {scene}, got {len(matches)}')
    return matches[0]


def place_frame(canvas: Image.Image, capture: Path, top: int) -> None:
    with Image.open(capture) as source:
        if source.format != 'PNG' or not (720 <= source.width < source.height and source.height >= 1280):
            raise ValueError(f'Expected a portrait Android PNG (at least 720×1280): {capture}')
        screen = source.convert('RGB')
    inset = 13
    width = canvas.width - 2 * (MARGIN + inset)
    height = canvas.height - top - 67 - 2 * inset
    screen.thumbnail((width, height), Image.Resampling.LANCZOS)
    left = (canvas.width - screen.width) // 2
    y = top + inset + (height - screen.height) // 2
    ImageDraw.Draw(canvas).rounded_rectangle(
        (left - inset, y - inset, left + screen.width + inset - 1, y + screen.height + inset - 1),
        radius=23, fill='#FFFFFF', outline=FRAME, width=3,
    )
    canvas.paste(screen, (left, y))


def render(scene: Scene, capture: Path, mascot: Image.Image) -> bytes:
    canvas = Image.new('RGB', DIMENSIONS, PAPER)
    draw = ImageDraw.Draw(canvas)
    if scene.name == 'home':
        draw.text((MARGIN, 59), '갤러리픽', font=font(52, bold=True), fill=SAGE, anchor='lt')
        title_font = font(99, bold=True)
        draw.text((MARGIN, 143), '사진과 동영상,', font=title_font, fill=INK, anchor='lt')
        draw.text((MARGIN, 245), '한눈에 정리', font=title_font, fill=INK, anchor='lt')
        canvas.paste(mascot, (canvas.width - MARGIN - mascot.width, 112), mascot)
        top = 378
    else:
        available_width = canvas.width - 2 * MARGIN
        title_font = font(83, bold=True)
        while draw.textlength(scene.title, font=title_font) > available_width:
            title_font = font(title_font.size - 2, bold=True)
        draw.text((MARGIN, 102), scene.title, font=title_font, fill=INK, anchor='lt')
        draw.text((MARGIN, 216), scene.caption, font=font(43), fill=SECONDARY, anchor='lt')
        top = 307
    place_frame(canvas, capture, top)
    buffer = BytesIO()
    canvas.save(buffer, format='PNG', optimize=True)
    result = buffer.getvalue()
    if len(result) > MAX_IMAGE_BYTES:
        raise ValueError(f'Composited image exceeds 8 MB: {scene.name}')
    return result


def save_preview(images: list[bytes], path: Path) -> None:
    width, height, gap = 225, 400, 12
    canvas = Image.new('RGB', (len(images) * width + (len(images) - 1) * gap, height), '#E7E8E3')
    for index, image in enumerate(images):
        with Image.open(BytesIO(image)) as source:
            thumbnail = source.resize((width, height), Image.Resampling.LANCZOS)
        canvas.paste(thumbnail, (index * (width + gap), 0))
    path.parent.mkdir(parents=True, exist_ok=True)
    canvas.save(path, format='PNG', optimize=True)


def package(captures: Path, cat: Path, output: Path, source_commit: str, source_run: str,
            preview: Path | None = None) -> None:
    if not re.fullmatch(r'[0-9a-f]{40}', source_commit):
        raise ValueError('Expected a 40-character capture source SHA')
    if not re.fullmatch(r'[1-9][0-9]*', source_run):
        raise ValueError('Expected the capture workflow run ID')
    with Image.open(cat) as source:
        mascot = source.convert('RGBA')
    artwork = mascot.getchannel('A').getbbox()
    if artwork is None:
        raise ValueError('The header mascot artwork is empty')
    mascot = mascot.crop(artwork)
    mascot.thumbnail((242, 225), Image.Resampling.LANCZOS)

    sources = [find_capture(captures, scene.name) for scene in SCENES]
    originals = [sha256(path) for path in sources]
    if len(set(originals)) != len(SCENES):
        raise ValueError('The eight screens must use distinct Android captures')
    images = [render(scene, capture, mascot) for scene, capture in zip(SCENES, sources)]
    output.mkdir(parents=True, exist_ok=True)
    manifest = {
        'app': 'GalliPick',
        'locale': 'ko-KR',
        'screenshot_source_commit': source_commit,
        'screenshot_source_workflow_run': source_run,
        'provenance': 'Genuine Android emulator screenshots with test media and Korean title framing.',
        'source_screens': [scene.name for scene in SCENES],
        'screenshots': [],
    }
    for index, (scene, capture, original, image) in enumerate(zip(SCENES, sources, originals, images), 1):
        target = output / f'{index:02d}-{scene.name}.png'
        target.write_bytes(image)
        manifest['screenshots'].append({
            'file': target.name,
            'source': capture.name,
            'source_sha256': original,
            'dimensions': list(DIMENSIONS),
            'sha256': sha256(target),
            'alt': scene.alt,
        })
    (output / 'manifest.json').write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + '\n',
                                          encoding='utf-8')
    if preview is not None:
        save_preview(images, preview)
    print(f'Packaged {len(SCENES)} ko-KR Play phone screenshots from {source_commit} (run {source_run})')


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--captures', type=Path, required=True)
    parser.add_argument('--cat', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--source-commit', required=True)
    parser.add_argument('--source-run', required=True)
    parser.add_argument('--preview', type=Path, help='Optional 225×400 per-image review strip outside the listing assets')
    args = parser.parse_args()
    package(args.captures, args.cat, args.output, args.source_commit, args.source_run, args.preview)


if __name__ == '__main__':
    main()
