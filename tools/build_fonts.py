# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (c) 2026 Apadev
"""Builds the bundled static fonts in src/main/assets/fonts from the OFL variable fonts (style C type:
Baloo 2 for headings and numbers, Nunito for body). Static instances in assets load on API 24 (res/font and variable
fonts need 26) and the Latin + Latin Extended-A subset keeps Turkish and keeps the APK small.

    python tools/build_fonts.py <Baloo2-Variable.ttf> <Nunito[wght].ttf>

Sources: github.com/EkType/Baloo2, github.com/googlefonts/nunito (both OFL-1.1, no reserved
font name). The licences are in src/main/assets/licences/.
"""
import sys
from pathlib import Path

from fontTools.subset import Options, Subsetter
from fontTools.ttLib import TTFont
from fontTools.varLib.instancer import instantiateVariableFont

OUT = Path(__file__).resolve().parent.parent / "src/main/assets/fonts"
# Basic Latin, Latin-1, Latin Extended-A (Turkish ğ ş ı İ), punctuation, arrows, a few symbols.
UNICODES = (list(range(0x20, 0x7F)) + list(range(0xA0, 0x180)) + list(range(0x2010, 0x2030))
            + [0x2032, 0x2033, 0x2039, 0x203A, 0x20AC, 0x2122, 0x2190, 0x2191, 0x2192, 0x2193, 0x2026, 0x00B7])


def build(source: str, weight: int, name: str) -> None:
    font = TTFont(source)
    instantiateVariableFont(font, {"wght": weight}, inplace=True, updateFontNames=False)
    options = Options()
    options.layout_features = ["kern", "liga", "tnum", "lnum", "ccmp", "locl", "mark", "mkmk"]
    options.name_IDs = ["*"]
    options.notdef_outline = True
    subsetter = Subsetter(options)
    subsetter.populate(unicodes=UNICODES)
    subsetter.subset(font)
    OUT.mkdir(parents=True, exist_ok=True)
    target = OUT / name
    font.save(target)
    print(target, target.stat().st_size)


if __name__ == "__main__":
    baloo, nunito = sys.argv[1], sys.argv[2]
    build(baloo, 800, "baloo2_extrabold.ttf")
    build(nunito, 700, "nunito_bold.ttf")
    build(nunito, 800, "nunito_extrabold.ttf")
