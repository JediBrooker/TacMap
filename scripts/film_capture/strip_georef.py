#!/usr/bin/env python3
"""Make a metadata-free copy of a GeoPDF, for the film's manual-calibration shot.

    python3 scripts/film_capture/strip_georef.py samples/USGS_SF_North.pdf \
        ios/build/film-captures/fixtures/USGS_SF_North_paper.pdf

Removes the georeference TacMap reads (/VP, /LGIDict and /Measure on each page,
/LGIDict on the catalog). Everything else, layers included, is copied as is, so
the page draws exactly like the original.
"""
import argparse
from pathlib import Path

from pypdf import PdfWriter

PAGE_KEYS = ("/VP", "/LGIDict", "/Measure")


def strip(src: Path, dst: Path) -> None:
    writer = PdfWriter(clone_from=str(src))
    for page in writer.pages:
        for key in PAGE_KEYS:
            if key in page:
                del page[key]
    root = writer.root_object
    if "/LGIDict" in root:
        del root["/LGIDict"]
    Path(dst).parent.mkdir(parents=True, exist_ok=True)
    with open(dst, "wb") as f:
        writer.write(f)


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawTextHelpFormatter)
    ap.add_argument("src", type=Path)
    ap.add_argument("dst", type=Path)
    args = ap.parse_args(argv)
    strip(args.src, args.dst)
    print(f"wrote {args.dst}")


if __name__ == "__main__":
    main()
