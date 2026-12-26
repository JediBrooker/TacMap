#!/usr/bin/env python3
"""Compose the 3.1.4 compass units slides (14 + 15), english and german.

    python3 scripts/store_capture/compose_compass.py PROFILE RAW_DIR [CROP_EN CROP_DE]

RAW_DIR holds map-en.png, map-de.png, settings-en.png, settings-de.png from the
device. The settings capture gets cropped just above the Map orientation footer,
the sim and emulator have no compass so that footer says Heading Up is
unavailable, which a real phone never shows. CROP_* is that cut as a fraction of
the capture height, read off the raw shot per device. An optional
RAW_DIR/callouts.json ({"en": [[x0,y0,x1,y1], ...], "de": [...]}) names the
compass chip, G-M label and measure readout on the map capture, which get
magnified above the phone on slide 14.

Writes docs/store/<target>/14-compass-units.png + 15-compass-settings.png and the
german pair under docs/store/<target>/de/.
"""
import json
import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import store_screenshots as ss
from compose_updates import PROFILES, ROOT

SLIDES = {
    'en': [
        ('14-compass-units', 'map', '14 · COMPASS UNITS', 'Mils or degrees',
         'One setting switches the compass, measure bearings and the G-M angle together.', 'green'),
        ('15-compass-settings', 'settings', '15 · SETTINGS', 'Your units, your call',
         'Pick Mils (6400) or Degrees (360°) under Compass units. Mils stays the default.', 'blue'),
    ],
    'de': [
        ('14-compass-units', 'map', '14 · KOMPASSEINHEITEN', 'Strich oder Grad',
         'Eine Einstellung schaltet Kompass, Peilung im Messwerkzeug und G-M-Winkel gemeinsam um.', 'green'),
        ('15-compass-settings', 'settings', '15 · EINSTELLUNGEN', 'Deine Einheit, deine Wahl',
         'Wähle unter „Kompasseinheiten“ Strich (6400) oder Grad (360°). Standard bleibt Strich.', 'blue'),
    ],
}


def main():
    profile, raw = sys.argv[1], Path(sys.argv[2])
    crops = {'en': float(sys.argv[3]), 'de': float(sys.argv[4])} if len(sys.argv) > 4 else {}
    w, h, target = PROFILES[profile]
    callouts = json.loads((raw / 'callouts.json').read_text()) if (raw / 'callouts.json').exists() else {}
    for lang, slides in SLIDES.items():
        out = ROOT / 'docs/store' / target / ('de' if lang == 'de' else '')
        out.mkdir(parents=True, exist_ok=True)
        for name, src, eyebrow, headline, sub, accent in slides:
            cfg = dict(src=f'{src}-{lang}.png', eyebrow=eyebrow, headline=headline, subcaption=sub, accent=accent)
            if src == 'settings' and lang in crops:
                cfg['crop_bottom'] = crops[lang]
            if src == 'map' and callouts.get(lang):
                cfg['callouts'] = callouts[lang]
            path = out / f'{name}.png'
            ss.render(cfg, w, h, str(raw), str(path))
            print(path)


if __name__ == '__main__':
    main()
