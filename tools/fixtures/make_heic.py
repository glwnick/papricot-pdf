#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes a small HEIC picture as phones take them (ISO 23008-12): 256 by 128 pixels, red and green above, blue and yellow
below, with a place in its EXIF data. FFmpeg with libx265 codes the picture; the file around it is written here, as FFmpeg
writes none.

    python3 -I tools/fixtures/make_heic.py core/storage/src/androidTest/assets/four-colors.heic
"""

import struct
import subprocess
import sys

WIDTH, HEIGHT = 256, 128
COLORS = ((255, 0, 0), (0, 255, 0), (0, 0, 255), (255, 255, 0))
PLACE = b"44 26 N 26 6 E"


def box(kind, *parts):
    data = b"".join(parts)
    return struct.pack(">I", len(data) + 8) + kind + data


def full(kind, version, *parts, flags=0):
    return box(kind, struct.pack(">I", version << 24 | flags), *parts)


def coded():
    """The picture as HEVC units, without their start codes."""
    pixels = bytes(value for y in range(HEIGHT) for x in range(WIDTH) for value in COLORS[(y >= HEIGHT // 2) * 2 + (x >= WIDTH // 2)])
    command = ["ffmpeg", "-v", "error", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{WIDTH}x{HEIGHT}", "-i", "-", "-vf",
               "scale=out_color_matrix=bt601:out_range=pc", "-pix_fmt", "yuvj420p", "-frames:v", "1", "-c:v", "libx265",
               "-x265-params", "log-level=none:info=0:crf=12:keyint=1:range=full:colorprim=1:transfer=13:colormatrix=6",
               "-profile:v", "mainstillpicture", "-f", "hevc", "-"]
    stream = subprocess.run(command, input=pixels, stdout=subprocess.PIPE, check=True).stdout
    return [unit.strip(b"\0") for unit in stream.replace(b"\0\0\0\1", b"\0\0\1").split(b"\0\0\1") if unit.strip(b"\0")]


def configuration(units):
    """An hvcC box with the sets of parameters, whose sequence has the profile and level (14496-15, 8.3.3)."""
    sets = {kind: [unit for unit in units if unit[0] >> 1 & 0x3F == kind] for kind in (32, 33, 34)}
    # The profile and level follow the two bytes of the unit's header and one of the set, without the bytes that keep marks out.
    profile = sets[33][0].replace(b"\0\0\3", b"\0\0")[3:15]
    head = b"\1" + profile + struct.pack(">HBBBBHB", 0xF000, 0xFC, 0xFD, 0xF8, 0xF8, 0, 0x0F) + bytes([len(sets)])
    arrays = b"".join(struct.pack(">BH", 0x80 | kind, len(found)) + b"".join(struct.pack(">H", len(unit)) + unit for unit in found)
                      for kind, found in sets.items())
    return box(b"hvcC", head, arrays)


def exif():
    """A comment that says where the picture was taken, in the first directory."""
    entry = struct.pack(">HHII", 0x010E, 2, len(PLACE) + 1, 26)
    return struct.pack(">I", 6) + b"Exif\0\0" + b"MM\0*" + struct.pack(">IH", 8, 1) + entry + struct.pack(">I", 0) + PLACE + b"\0"


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    units = coded()
    picture = b"".join(struct.pack(">I", len(unit)) + unit for unit in units if unit[0] >> 1 & 0x3F < 32)
    items = (picture, exif())

    def meta(first):
        places = [first, first + len(picture)]
        located = b"".join(struct.pack(">HHHII", number, 0, 1, place, len(item))
                           for number, (place, item) in enumerate(zip(places, items), 1))
        infos = [full(b"infe", 2, struct.pack(">HH", number, 0), kind, b"\0") for number, kind in ((1, b"hvc1"), (2, b"Exif"))]
        properties = box(b"ipco", configuration(units), full(b"ispe", 0, struct.pack(">II", WIDTH, HEIGHT)),
                         full(b"pixi", 0, b"\3\x08\x08\x08"))
        return full(
            b"meta", 0,
            full(b"hdlr", 0, b"\0" * 4 + b"pict" + b"\0" * 13),
            full(b"pitm", 0, struct.pack(">H", 1)),
            full(b"iloc", 0, struct.pack(">BBH", 0x44, 0, len(items)), located),
            full(b"iinf", 0, struct.pack(">H", len(infos)), *infos),
            full(b"iref", 0, box(b"cdsc", struct.pack(">HHH", 2, 1, 1))),
            box(b"iprp", properties, full(b"ipma", 0, struct.pack(">IHB", 1, 1, 3), b"\x81\x02\x03")),
        )

    kind = box(b"ftyp", b"heic", b"\0" * 4, b"mif1heic")
    first = len(kind) + len(meta(0)) + 8
    with open(sys.argv[1], "wb") as file:
        file.write(kind + meta(first) + box(b"mdat", *items))


if __name__ == "__main__":
    main()
