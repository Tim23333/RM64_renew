"""Pack the selected PaPa clips from the project's pinned Android reference APK."""

import argparse
from hashlib import sha256
from io import BytesIO
import json
from pathlib import Path
from tempfile import TemporaryDirectory
from uuid import NAMESPACE_URL, uuid5
from xml.etree import ElementTree
from zipfile import ZipFile
import sys

from PIL import Image


ROOT = Path(__file__).resolve().parents[1]
APK_SHA = 'b46d981d54fa2cd60dcb3a37b81dc98f3baeb5a5a3cc0300780d6b9794cce795'
AE_NAMES = ('PaPa_allcombo_base_black', 'PaPa_allcombo_add_01', 'PaPa_allcombo_text',
            'PaPa_allcombo_add_02', 'eff_new_star01', 'eff_finish_S',
            'key_Key', 'EFF_UI_02_colour_light01')
HIT_ATLASES = {17: 'eff_note_00', 18: 'eff_note_03', 58: 'new_note_01',
               59: 'new_note_02', 60: 'new_note_05'}


def pair(node, key):
    return list(map(float, node.findtext(key).split(',')))


def write_json(path, data):
    path.write_bytes((json.dumps(data, ensure_ascii=False, indent=2) + '\n').encode('utf8'))


def pack(apk, parse_atlas, out):
    assert sha256(apk.read_bytes()).hexdigest() == APK_SHA
    members, atlases, textures, images, offsets, clips = {}, {}, {}, {}, {}, {}
    ui = 'assets/data/res/ui/'
    with ZipFile(apk) as archive, TemporaryDirectory() as scratch:
        def read(name):
            data = archive.read(name)
            members[name] = sha256(data).hexdigest()
            return data

        def frame(source, index):
            key = f'{source}:{index}'
            if key in images:
                return key
            if source not in atlases:
                path = Path(scratch, f'{source}.bsprite')
                path.write_bytes(read(ui + path.name))
                atlases[source] = parse_atlas(path)
            atlas = atlases[source]
            record = atlas['frames'][index]
            bx, by, w, h = record['bounds']
            if not record['parts']:
                return None
            raster = Image.new('RGBA', (w, h))
            for part in record['parts']:
                name = ui + atlas['textures'][part['textureIndex']] + '.png'
                if name not in textures:
                    textures[name] = Image.open(BytesIO(read(name))).convert('RGBA')
                x, y, pw, ph = part['rect']
                dx, dy = part['translation']
                assert part['flags'] == 0 and x + pw <= textures[name].width and y + ph <= textures[name].height
                raster.paste(textures[name].crop((x, y, x + pw, y + ph)), (dx - bx, dy - by))
            images[key], offsets[key] = raster, [bx, by]
            return key

        for filename in AE_NAMES:
            data = read(f'assets/ui/AnimRes/{filename}.ae').decode('gb18030')
            for clip in ElementTree.fromstring(data).findall('Anim'):
                layers = []
                for layer in clip.findall('LayerList/Layer'):
                    keys = []
                    for node in layer.findall('Key'):
                        source, _, index = node.findtext('SpriteFrame').split(',')
                        assert node.findtext('Color') == '-1'
                        keys.append(dict(tick=int(node.findtext('Time')), frame=frame(source, int(index)),
                                         pivot=pair(node, 'Pivot'), trans=pair(node, 'Trans'),
                                         scale=pair(node, 'Scale'), angle=float(node.findtext('Angle')),
                                         alpha=float(node.findtext('Alpha')), smooth=node.findtext('Smooth') == 'True'))
                    layers.append(dict(name=layer.get('Name') or f'Layer:{len(layers)}', keys=keys))
                clips[clip.attrib['Name']] = dict(loop=clip.findtext('Loop') == 'True',
                                                 loopStartTick=int(clip.findtext('LoopStartTime')),
                                                 endTick=1 + max(key['tick'] for layer in layers for key in layer['keys']),
                                                 layers=layers)

        for uid, source in HIT_ATLASES.items():
            names = [frame(source, index) for index in range(16)]
            assert all(names)
            keys = [dict(tick=index, frame=name, pivot=[0, 0], trans=[0, 0], scale=[1, 1],
                         angle=0, alpha=1, smooth=False) for index, name in enumerate(names)]
            clips[f'hit_{uid}'] = dict(loop=False, loopStartTick=0, endTick=len(keys),
                                      layers=[dict(name='Hit', keys=keys)])

    atlas = Image.new('RGBA', (2048, 4096))
    x = y = row = 0
    frames = {}
    for name, image in sorted(images.items(), key=lambda item: (-item[1].height, item[0])):
        w, h = image.size
        if x + w > atlas.width:
            x, y, row = 0, y + row + 2, 0
        assert w <= atlas.width and y + h <= atlas.height, name
        atlas.paste(image, (x, y))
        frames[name] = dict(rect=[x, y, w, h], offset=offsets[name])
        x, row = x + w + 2, max(row, h)

    out.mkdir(parents=True, exist_ok=True)
    image, index = out / 'presentation.png', out / 'layout.json'
    atlas.crop((0, 0, atlas.width, y + row)).save(image)
    write_json(index, dict(frames=frames, clips=clips))
    for path, importer, version in ((out, 'directory', '1.2.0'), (image, 'image', '1.0.27'),
                                    (index, 'json', '1.0.0')):
        name = path.relative_to(ROOT).as_posix()
        write_json(path.with_name(path.name + '.meta'), dict(ver=version, importer=importer, imported=True,
            uuid=str(uuid5(NAMESPACE_URL, 'rm64:/' + name)), files=[], subMetas={}, userData={}))
    return dict(apkSha256=APK_SHA, inputs=members, outputs={path.relative_to(ROOT).as_posix():
                sha256(path.read_bytes()).hexdigest() for path in (image, index)})


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', type=Path)
    parser.add_argument('atlas_converter', type=Path, help='Evidence tools/converter directory')
    args = parser.parse_args()
    sys.dont_write_bytecode = True
    sys.path.insert(0, str(args.atlas_converter))
    from atlas import parse_atlas

    receipt = pack(args.apk, parse_atlas, ROOT / 'app/assets/resources/papa-effects')
    write_json(ROOT / 'docs/design/B26-PAPA-EFFECTS-ASSET-PROVENANCE.json', receipt)
