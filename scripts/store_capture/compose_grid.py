#!/usr/bin/env python3
"""Compose the 3.3.0 grid slide (16), english and german.

    python3 scripts/store_capture/compose_grid.py PROFILE RAW_DIR

RAW_DIR holds grid-en.png and grid-de.png from the device: Angel Island on the
USGS San Francisco North sheet, zoomed in far enough for the 100 m lines, with
online lookups on so the elevation is a real one. English is set to feet, german
to metres.

Writes docs/store/<target>/16-grid.png and docs/store/<target>/de/16-grid.png.
"""
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import store_screenshots as ss
from compose_updates import PROFILES, ROOT

SLIDES = {
    'en': ('16 · MGRS GRID', 'A grid you can read',
           'Numbers on every edge, and 100 m squares when you zoom in. Tap the elevation for metres or feet.'),
    'de': ('16 · MGRS-GITTER', 'Das Gitter klar im Blick',
           'Zahlen an allen Rändern und 100-m-Quadrate beim Hineinzoomen. Tippe auf die Höhe für Meter oder Fuß.'),
}


def main():
    profile, raw = sys.argv[1], Path(sys.argv[2])
    w, h, target = PROFILES[profile]
    for lang, (eyebrow, headline, sub) in SLIDES.items():
        out = ROOT / 'docs/store' / target / ('de' if lang == 'de' else '')
        out.mkdir(parents=True, exist_ok=True)
        cfg = dict(src=f'grid-{lang}.png', eyebrow=eyebrow, headline=headline, subcaption=sub, accent='green')
        ss.render(cfg, w, h, str(raw), str(out / '16-grid.png'))
        print(out / '16-grid.png')


if __name__ == '__main__':
    main()
