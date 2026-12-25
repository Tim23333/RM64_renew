"""Generate standalone silent local test ZIPs for RM64 dev. Requires ffmpeg on PATH."""
import argparse
import base64
from pathlib import Path
import struct
import subprocess
from zipfile import ZipFile, ZIP_DEFLATED


def imd(seconds, notes):
    header = struct.pack("<IIIdHI", seconds * 1000, 1, 0, 120., 0x0303, len(notes))
    return header + b"".join(struct.pack("<HIBi", 0, ms, lane, 0) for ms, lane in notes)


def papa(title, seconds, count, width, height):
    stream = [f'<CTimeStream xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:type="CNoteStream">'
              f'<mLength>{seconds}</mLength><mStartDelay>0</mStartDelay><mSongName>{title}</mSongName>'
              f'<mJudgeCnt>{count}</mJudgeCnt><mBPM>120</mBPM><mChildStreams/>'
              f'<mCanvasSize><x>{width}</x><y>{height}</y></mCanvasSize><mDefaultCamSize>320</mDefaultCamSize>'
              '<mFixCamSize>false</mFixCamSize><mShowBG>true</mShowBG><mNotes>']
    for i in range(count):
        ms = 3000 + i * 1000
        point = f"<x>{width // 2 + 160 * (i % 3 - 1)}</x><y>{height // 2}</y>"
        stream.append(f'<CNoteBase xsi:type="CNoteSingle"><mIdx>{i}</mIdx><mTick>{ms}</mTick>'
                      f'<mShowNoteTick>{ms - 800}</mShowNoteTick><mPos>{point}</mPos><mStartPos>{point}</mStartPos>'
                      '<mDrawArrow>false</mDrawArrow><mArrowRota>0</mArrowRota><mDrawLink>false</mDrawLink>'
                      '<mLinkPos><x>0</x><y>0</y></mLinkPos><mLinkNoteIdx>-1</mLinkNoteIdx></CNoteBase>')
    stream.append("</mNotes><mCamList/><mBPMList/></CTimeStream>")
    return base64.b64encode("".join(stream).encode())


def mixed(seconds, keys):
    # Both slide directions, an isolated hold, a two-hand chord and one chord across all lanes.
    notes = [(1, 3000, 0, 1), (1, 4000, keys - 1, -1), (2, 5000, 1, 180),
             (2, 6000, 0, 160), (0, 6000, keys - 1, 0)]
    notes.extend((0, 7000, lane, 0) for lane in range(keys))
    notes.extend([(0, 8000, 1, 0), (1, 9000, 2, -1), (0, 10000, 0, 0)])
    header = struct.pack("<IIIdHI", seconds * 1000, 1, 0, 120., 0x0303, len(notes))
    return header + b"".join(struct.pack("<HIBi", *row) for row in notes)


def charts(label, seconds):
    if label == "Mixed":
        for keys in (4, 5, 6):
            yield f"mixed_{keys}k_ez.imd", mixed(seconds, keys)
        return
    if label == "Chords":
        lanes = [(0, 3), (1, 2), (0, 1, 3), (0, 1, 2, 3), (0, 2), (1, 3), (1, 2)]
        notes = [(3000 + i * 1000, lane) for i, chord in enumerate(lanes) for lane in chord]
        yield "chords_4k_ez.imd", imd(seconds, notes)
        return
    for i, (short, long_name) in enumerate(zip(("ez", "nm", "hd"), ("Easy", "Normal", "Hard"))):
        count = 8 + i * 3
        if label == "518":
            for keys in (4, 5, 6):
                notes = [(3000 + j * 1000, j % keys) for j in range(count)]
                yield f"lab_{keys}k_{short}.imd", imd(seconds, notes)
        # The smaller canvas deliberately exercises an off-camera boundary.
        size = (1920, 1280) if label == "518" else (3840, 2560)
        yield f"lab_Papa_{long_name}.mde", papa("RM64 Lab " + label, seconds, count, *size)


def generate(directory, *, mixed_only=False):
    directory.mkdir(exist_ok=True, parents=True)
    samples = (("Mixed", 14),) if mixed_only else (("518", 20), ("Touch", 21), ("Chords", 13))
    for label, seconds in samples:
        path = directory / f"RM64-Lab-{label}.zip"
        silence = subprocess.check_output(["ffmpeg", "-hide_banner", "-loglevel", "error", "-f", "lavfi",
                                           "-i", "anullsrc=r=44100:cl=stereo", "-t", str(seconds),
                                           "-f", "mp3", "-b:a", "96k", "-"])
        with ZipFile(path, "x", compression=ZIP_DEFLATED) as archive:
            archive.writestr(f"RM64 Lab {label}.mp3", silence)
            for name, data in charts(label, seconds):
                archive.writestr(name, data)
        print(path)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="ZIP destination. Existing archives are never overwritten.")
    parser.add_argument("--mixed", action="store_true", help="Only generate the 4K/5K/6K slide, hold and chord ZIP.")
    args = parser.parse_args()
    generate(args.output, mixed_only=args.mixed)
