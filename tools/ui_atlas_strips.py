"""Check or extrude a one-texel gutter around packed one-pixel UI frames."""

import argparse
from hashlib import sha256
import json
from pathlib import Path

from PIL import Image


ROOT = Path(__file__).resolve().parents[1]
RESOURCES = 'app/assets/resources/'
HOME_LAYOUT = RESOURCES + 'home/pages.json'


def ui_atlases():
    files = set(json.loads((ROOT / 'bridge/jsb/build-inputs.json').read_bytes())['files'])
    for name in sorted(files):
        if not name.startswith(RESOURCES) or not (name.endswith('/layout.json') or name == HOME_LAYOUT):
            continue
        layout = ROOT / name
        data = json.loads(layout.read_bytes())
        if name != HOME_LAYOUT and 'nodes' not in data:
            continue  # Effect and note-mesh atlases use their own UV contracts.
        frames = data['frames']
        if name == HOME_LAYOUT:
            frames = {key: rect for key, rect in frames.items() if not key.startswith('Logo:')}
        image = layout.with_name('chrome.png' if name == HOME_LAYOUT else 'presentation.png')
        if image.relative_to(ROOT).as_posix() in files:
            yield layout, image, frames


def gutter(image, frames):
    pixels = image.load()
    width, height = image.size
    strips = {key: rect for key, rect in frames.items() if 1 in rect[2:]}
    wanted = {}
    for key, (x, y, w, h) in strips.items():
        for sy in range(y - 1, y + h + 1):
            for sx in range(x - 1, x + w + 1):
                if x <= sx < x + w and y <= sy < y + h:
                    continue
                # Cocos UI atlases can still use REPEAT at the outer texture boundary.
                dest = sx % width, sy % height
                color = pixels[min(max(sx, x), x + w - 1), min(max(sy, y), y + h - 1)]
                if wanted.setdefault(dest, color) != color:
                    raise ValueError(f'{key} needs a wider atlas gutter at {dest}')

    for key, (x, y, w, h) in frames.items():
        if any((sx, sy) in wanted for sx in range(x, x + w) for sy in range(y, y + h)):
            raise ValueError(f'gutter overlaps declared frame {key}')
    return strips, {point: color for point, color in wanted.items() if pixels[point] != color}


def digest(file):
    return sha256(file.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--write', action='store_true', help='Fill unused transparent gutters instead of checking')
    parser.add_argument('--receipt', type=Path, help='Write hashes and affected frame names as JSON')
    args = parser.parse_args()
    records = []
    failures = []
    for layout, path, frames in ui_atlases():
        image = Image.open(path).convert('RGBA')
        strips, changes = gutter(image, frames)
        if not strips:
            continue
        relative = path.relative_to(ROOT).as_posix()
        before = digest(path)
        if changes and args.write:
            for point in changes:
                if image.getpixel(point)[3]:
                    raise ValueError(f'{relative} has an occupied gutter at {point}; repack with space for extrusion')
            for point, value in changes.items():
                image.putpixel(point, value)
            image.save(path)
        elif changes:
            failures.append(f'{relative}: {len(changes)} unpadded gutter pixels')
        records.append(dict(atlas=relative, layoutSha256=digest(layout), beforeSha256=before,
                            afterSha256=digest(path), frames=list(strips), gutterChanges=len(changes)))
    if failures:
        raise SystemExit('\n'.join(failures))
    if args.receipt:
        args.receipt.write_text(json.dumps(records, indent=2) + '\n', encoding='utf-8')
    print(f'PASS_UI_ATLAS_STRIPS atlases={len(records)} frames={sum(len(row["frames"]) for row in records)}')


if __name__ == '__main__':
    main()
