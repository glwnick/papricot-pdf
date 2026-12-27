#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes the made-up documents shown in Papricot's store screenshots (scripts/store-shots.sh) into a folder.

Every word and picture is the project's own, so the screenshots name no real product, person or publication:
- The Apricot Orchard.pdf: a small illustrated handbook with a printed table of contents that links to its chapters,
  a nested outline, pictures (painted here as raster images, so night mode keeps them as they are), a table and two
  columns of text;
- six shorter documents with covers of their own, so home shows a varied list of recent files;
- Workshop sign-up.pdf: a form with fields to fill in and a place to sign;
- Letter to the landlord.pdf: a letter with a name, an address and numbers to redact, all of them invented.

It needs pycairo and the Noto Sans and Noto Serif fonts.

    python3 -I tools/store/make_demo_documents.py OUTPUT_FOLDER
"""

import math
import random
import re
import sys
from pathlib import Path

import cairo

# A5 in points: a book-like page that fills a phone's width.
WIDTH, HEIGHT = 420, 595
MARGIN = 44
SERIF, SANS = "Noto Serif", "Noto Sans"
INK = (0.13, 0.10, 0.08)
MUTED = (0.38, 0.32, 0.28)
ACCENT = (0.56, 0.30, 0.04)
PAPER_TINT = (1.0, 0.97, 0.94)


def rgb(hex_color: str) -> tuple[float, float, float]:
    return tuple(int(hex_color[i:i + 2], 16) / 255 for i in (1, 3, 5))


class Writer:
    """Lays text out on one page of a PDF from the top down, wrapping words at the text column's width."""

    def __init__(self, context: cairo.Context, left: float = MARGIN, width: float = WIDTH - 2 * MARGIN, top: float = MARGIN):
        self.c, self.left, self.width, self.y = context, left, width, top

    def font(self, family: str, size: float, bold: bool = False, italic: bool = False):
        self.c.select_font_face(family, cairo.FONT_SLANT_ITALIC if italic else cairo.FONT_SLANT_NORMAL,
                                cairo.FONT_WEIGHT_BOLD if bold else cairo.FONT_WEIGHT_NORMAL)
        self.c.set_font_size(size)

    def lines(self, text: str) -> list[str]:
        words, lines, line = text.split(), [], ""
        for word in words:
            candidate = f"{line} {word}".strip()
            if self.c.text_extents(candidate).x_advance > self.width and line:
                lines.append(line)
                line = word
            else:
                line = candidate
        return lines + ([line] if line else [])

    def paragraph(self, text: str, family: str = SERIF, size: float = 10.5, leading: float = 1.5,
                  color=INK, bold: bool = False, italic: bool = False, after: float = 7, justify: bool = True):
        self.font(family, size, bold, italic)
        self.c.set_source_rgb(*color)
        lines = self.lines(text)
        for index, line in enumerate(lines):
            self.y += size * leading
            words = line.split()
            if justify and index < len(lines) - 1 and len(words) > 1:
                natural = sum(self.c.text_extents(w).x_advance for w in words)
                gap = (self.width - natural) / (len(words) - 1)
                x = self.left
                for word in words:
                    self.c.move_to(x, self.y)
                    self.c.show_text(word)
                    x += self.c.text_extents(word).x_advance + gap
            else:
                self.c.move_to(self.left, self.y)
                self.c.show_text(line)
        self.y += after

    def heading(self, text: str, size: float = 19, before: float = 0, after: float = 6):
        self.y += before
        self.paragraph(text, SANS, size, 1.2, ACCENT, bold=True, after=after, justify=False)

    def label(self, text: str, size: float = 8.5, color=MUTED, after: float = 2):
        self.paragraph(text.upper(), SANS, size, 1.4, color, bold=True, after=after, justify=False)


def chapter_header(c: cairo.Context, number: int, title: str, page: int) -> Writer:
    c.set_source_rgb(*rgb("#FFF1E9"))
    c.rectangle(0, 0, WIDTH, 96)
    c.fill()
    w = Writer(c, top=30)
    w.label(f"Chapter {number}", color=ACCENT)
    w.heading(title, 22, after=0)
    footer(c, page)
    w.y = 96 + 8
    return w


def footer(c: cairo.Context, page: int):
    c.select_font_face(SANS, cairo.FONT_SLANT_NORMAL, cairo.FONT_WEIGHT_NORMAL)
    c.set_font_size(8)
    c.set_source_rgb(*MUTED)
    text = f"The Apricot Orchard  ·  {page}"
    c.move_to((WIDTH - c.text_extents(text).x_advance) / 2, HEIGHT - 24)
    c.show_text(text)


def painting(width: int, height: int, seed: int, evening: bool = True) -> cairo.ImageSurface:
    """An orchard on hills under a warm sky, painted pixel by pixel into an image, as a photo would be embedded."""
    rng = random.Random(seed)
    image = cairo.ImageSurface(cairo.FORMAT_RGB24, width, height)
    p = cairo.Context(image)
    sky = cairo.LinearGradient(0, 0, 0, height * 0.7)
    if evening:
        for offset, color in ((0, "#7FB3D9"), (0.55, "#F6C28B"), (1, "#F39A5B")):
            sky.add_color_stop_rgb(offset, *rgb(color))
    else:
        for offset, color in ((0, "#6FA8DC"), (1, "#CFE6F5")):
            sky.add_color_stop_rgb(offset, *rgb(color))
    p.set_source(sky)
    p.paint()
    sun = cairo.RadialGradient(width * 0.72, height * 0.42, 0, width * 0.72, height * 0.42, height * 0.35)
    sun.add_color_stop_rgba(0, 1, 0.95, 0.75, 1)
    sun.add_color_stop_rgba(0.25, 1, 0.85, 0.55, 0.9)
    sun.add_color_stop_rgba(1, 1, 0.8, 0.5, 0)
    p.set_source(sun)
    p.paint()
    for index, (base, color) in enumerate(((0.55, "#8DB27A"), (0.66, "#6E9A5C"), (0.78, "#4F7D45"))):
        p.move_to(0, height)
        for x in range(0, width + 8, 8):
            y = height * base + math.sin(x / width * math.pi * (1.4 + index) + index) * height * 0.05
            p.line_to(x, y)
        p.line_to(width, height)
        p.close_path()
        p.set_source_rgb(*rgb(color))
        p.fill()
    for row in range(3):
        y = height * (0.66 + row * 0.11)
        size = height * (0.07 + row * 0.03)
        x = -size + rng.uniform(0, size)
        while x < width + size:
            p.set_source_rgb(0.33, 0.22, 0.14)
            p.rectangle(x - size * 0.08, y - size * 0.2, size * 0.16, size * 0.9)
            p.fill()
            p.set_source_rgb(*rgb(rng.choice(["#3E6B37", "#467A3D", "#386232"])))
            p.arc(x, y - size * 0.45, size * 0.62, 0, 2 * math.pi)
            p.fill()
            for _ in range(int(6 + row * 3)):
                angle, distance = rng.uniform(0, 2 * math.pi), rng.uniform(0, size * 0.5)
                p.set_source_rgb(*rgb(rng.choice(["#F59A3C", "#F7B25A", "#E9782A"])))
                p.arc(x + math.cos(angle) * distance, y - size * 0.45 + math.sin(angle) * distance, size * 0.07, 0, 2 * math.pi)
                p.fill()
            x += size * rng.uniform(1.5, 1.9)
    return image


def fruit_study(width: int, height: int) -> cairo.ImageSurface:
    """Apricots on a branch, close up, as a second picture."""
    image = cairo.ImageSurface(cairo.FORMAT_RGB24, width, height)
    p = cairo.Context(image)
    background = cairo.LinearGradient(0, 0, width, height)
    background.add_color_stop_rgb(0, *rgb("#DCE9D2"))
    background.add_color_stop_rgb(1, *rgb("#A9C79A"))
    p.set_source(background)
    p.paint()
    p.set_source_rgb(0.36, 0.24, 0.15)
    p.set_line_width(height * 0.05)
    p.set_line_cap(cairo.LINE_CAP_ROUND)
    p.move_to(-10, height * 0.25)
    p.curve_to(width * 0.3, height * 0.15, width * 0.6, height * 0.35, width + 10, height * 0.2)
    p.stroke()
    leaves = [(0.18, 0.12, -0.6), (0.45, 0.2, 0.5), (0.7, 0.13, -0.3), (0.86, 0.32, 0.8), (0.3, 0.38, 0.9)]
    for lx, ly, angle in leaves:
        p.save()
        p.translate(width * lx, height * ly)
        p.rotate(angle)
        p.scale(height * 0.2, height * 0.08)
        p.arc(0, 0, 1, 0, 2 * math.pi)
        p.restore()
        p.set_source_rgb(*rgb("#3F7A44"))
        p.fill()
    for fx, fy, r in ((0.28, 0.58, 0.2), (0.55, 0.62, 0.24), (0.8, 0.55, 0.18)):
        cx, cy, radius = width * fx, height * fy, height * r
        body = cairo.RadialGradient(cx - radius * 0.35, cy - radius * 0.35, radius * 0.1, cx, cy, radius)
        body.add_color_stop_rgb(0, *rgb("#FFD38A"))
        body.add_color_stop_rgb(0.6, *rgb("#F8A040"))
        body.add_color_stop_rgb(1, *rgb("#D9681F"))
        p.set_source(body)
        p.arc(cx, cy, radius, 0, 2 * math.pi)
        p.fill()
        p.set_source_rgba(0.85, 0.35, 0.15, 0.35)
        p.arc(cx + radius * 0.35, cy + radius * 0.1, radius * 0.45, 0, 2 * math.pi)
        p.fill()
        p.set_source_rgb(0.3, 0.2, 0.12)
        p.set_line_width(height * 0.015)
        p.move_to(cx, cy - radius * 0.95)
        p.line_to(cx - radius * 0.1, cy - radius * 1.35)
        p.stroke()
    return image


def place(c: cairo.Context, image: cairo.ImageSurface, x: float, y: float, width: float):
    scale = width / image.get_width()
    c.save()
    c.translate(x, y)
    c.scale(scale, scale)
    c.set_source_surface(image, 0, 0)
    c.paint()
    c.restore()
    return image.get_height() * scale


CHAPTERS = [
    ("Choosing a site", ["Sun and shelter", "Soil and drainage"]),
    ("Planting", ["When to plant", "Step by step"]),
    ("Pruning", ["The open centre", "Summer pruning"]),
    ("Harvest", ["Reading ripeness", "Varieties at a glance"]),
    ("In the kitchen", ["Apricot and almond tart"]),
]


def orchard(path: Path):
    surface = cairo.PDFSurface(str(path), WIDTH, HEIGHT)
    surface.set_metadata(cairo.PDF_METADATA_TITLE, "The Apricot Orchard")
    surface.set_metadata(cairo.PDF_METADATA_AUTHOR, "Papricot demo")
    surface.set_metadata(cairo.PDF_METADATA_CREATE_DATE, "2026-12-09T10:00:00")
    c = cairo.Context(surface)
    first_chapter_page = 3

    # 1: cover.
    c.set_source_rgb(*rgb("#FFF8F5"))
    c.paint()
    place(c, painting(1200, 1000, seed=7), 0, 0, WIDTH)
    w = Writer(c, top=372)
    w.label("A small handbook", 9, ACCENT, after=4)
    w.paragraph("The Apricot Orchard", SERIF, 30, 1.15, INK, bold=True, after=4, justify=False)
    w.paragraph("Growing, pruning and harvesting apricots in a home garden, from the first tree to the first tart.",
                SERIF, 12, 1.45, MUTED, italic=True, after=0, justify=False)
    c.show_page()

    # 2: printed contents, each line a link to its chapter.
    w = Writer(c, top=56)
    w.heading("Contents", 24, after=18)
    for index, (title, sections) in enumerate(CHAPTERS):
        page = first_chapter_page + index
        top = w.y
        w.font(SANS, 12.5, bold=True)
        c.set_source_rgb(*INK)
        w.y += 20
        c.move_to(MARGIN, w.y)
        c.show_text(f"{index + 1}   {title}")
        number = str(page)
        c.move_to(WIDTH - MARGIN - c.text_extents(number).x_advance, w.y)
        c.show_text(number)
        for section in sections:
            w.font(SERIF, 10.5)
            c.set_source_rgb(*MUTED)
            w.y += 17
            c.move_to(MARGIN + 22, w.y)
            c.show_text(section)
        w.y += 12
        # The area is given as an attribute: cairo 1.18 writes a damaged file for a link around a transparent fill.
        c.tag_begin(cairo.TAG_LINK, f"rect=[{MARGIN} {top:.1f} {WIDTH - 2 * MARGIN} {w.y - top:.1f}] page={page}")
        c.tag_end(cairo.TAG_LINK)
        c.set_source_rgb(*rgb("#E8D8CC"))
        c.rectangle(MARGIN, w.y - 4, WIDTH - 2 * MARGIN, 0.6)
        c.fill()
    footer(c, 2)
    c.show_page()

    # 3: choosing a site.
    w = chapter_header(c, 1, "Choosing a site", 3)
    w.heading("Sun and shelter", 13, before=6)
    w.paragraph("An apricot tree flowers earlier than almost any other fruit tree, often while the nights are still "
                "cold. The blossom is the tree's weak point: a single hard frost on open flowers can take a whole "
                "year's crop. The best place is therefore not the warmest corner of the garden but the most even one, "
                "where the morning sun arrives gently and cold air can drain away downhill.")
    w.paragraph("A wall that faces the sun works well in cooler regions. It stores the day's warmth and gives it back "
                "at night, and a tree trained flat against it is easy to cover with a sheet of fleece when frost is "
                "forecast. In warmer places a free-standing tree is happier, with room for air to move through the "
                "branches.")
    w.heading("Soil and drainage", 13, before=6)
    w.paragraph("Apricots like deep, well-drained soil and dislike standing water around their roots, especially in "
                "winter. Dig a test hole before planting and fill it with water: if it is still full the next day, "
                "plant on a low, wide mound instead of in the ground itself.")
    w.paragraph("A soil that is slightly alkaline suits them. Work in a few spadefuls of well-rotted compost over a "
                "wide circle rather than only in the planting hole, so the roots are encouraged to travel outwards.")
    w.paragraph("Good drainage, steady light and shelter from the coldest wind matter more than any variety you can "
                "buy.", SERIF, 11.5, 1.45, ACCENT, italic=True, after=0, justify=False)
    c.show_page()

    # 4: planting.
    w = chapter_header(c, 2, "Planting", 4)
    w.heading("When to plant", 13, before=6)
    w.paragraph("Bare-root trees are planted while they are dormant, from late autumn to early spring, whenever the "
                "ground is neither frozen nor waterlogged. Trees grown in pots can go in at any time of year, as long "
                "as they are watered through their first summer.")
    w.heading("Step by step", 13, before=6)
    steps = [
        "Soak the roots of a bare-root tree in a bucket of water for an hour.",
        "Dig a hole as deep as the roots and twice as wide, and loosen its sides with a fork.",
        "Drive a short stake in on the side of the prevailing wind before the tree goes in.",
        "Set the tree so that the graft union, the bump on the trunk, stays a hand's width above the soil.",
        "Fill in gradually, firming the soil gently with your foot, and water well.",
        "Tie the trunk to the stake with a soft, wide tie, and spread mulch in a wide ring.",
    ]
    for number, step in enumerate(steps, 1):
        top = w.y
        w.left, w.width = MARGIN + 22, WIDTH - 2 * MARGIN - 22
        w.paragraph(step, after=3, justify=False)
        c.set_source_rgb(*ACCENT)
        c.select_font_face(SANS, cairo.FONT_SLANT_NORMAL, cairo.FONT_WEIGHT_BOLD)
        c.set_font_size(10.5)
        c.move_to(MARGIN, top + 10.5 * 1.5)
        c.show_text(f"{number}.")
    w.left, w.width = MARGIN, WIDTH - 2 * MARGIN
    w.paragraph("In its first year the young tree needs water more than anything else. Give it a full can once a week "
                "in dry weather, slowly, so that it soaks in rather than running off.", after=0)
    c.show_page()

    # 5: pruning, with a picture.
    w = chapter_header(c, 3, "Pruning", 5)
    w.heading("The open centre", 13, before=6)
    w.paragraph("Most garden apricots are grown as an open goblet: three to five strong branches spread outwards from "
                "a short trunk, with the middle kept free so that sun reaches every fruit.")
    height = place(c, fruit_study(1000, 560), MARGIN, w.y + 8, WIDTH - 2 * MARGIN)
    w.y += 8 + height + 4
    w.paragraph("Fruit forms on short spurs and on the previous summer's growth.", SANS, 8.5, 1.4, MUTED, italic=True,
                after=6, justify=False)
    w.heading("Summer pruning", 13, before=4)
    w.paragraph("Unlike apples, apricots are pruned in summer, when the tree is growing and heals quickly. Cuts made in "
                "winter let in the diseases that wet weather carries. Remove dead and crossing branches first, then "
                "shorten the strongest new shoots by a third.", after=0)
    c.show_page()

    # 6: harvest, in two columns, with a table.
    w = chapter_header(c, 4, "Harvest", 6)
    gutter = 16
    column = (WIDTH - 2 * MARGIN - gutter) / 2
    top = w.y
    left = Writer(c, MARGIN, column, top)
    left.heading("Reading ripeness", 12, before=6)
    left.paragraph("A ripe apricot gives a little when pressed near the stalk and smells of honey. The green of the "
                   "skin has turned fully to gold, and the fruit comes away with a gentle twist.", size=9.5)
    left.paragraph("The fruits of one tree ripen over two or three weeks, so pick every other day.", size=9.5, after=0)
    right = Writer(c, MARGIN + column + gutter, column, top)
    right.paragraph("Handle them like eggs: a bruise turns brown within a day. Lay them in a single layer in a shallow "
                    "tray, never in a deep bucket.", size=9.5)
    right.paragraph("Fruit picked a few days early will soften at room temperature, but it never gains the sweetness "
                    "of fruit ripened on the tree.", size=9.5, after=0)
    w.y = max(left.y, right.y) + 8
    w.heading("Varieties at a glance", 12, before=4, after=10)
    rows = [("Variety", "Ripens", "Good for"), ("Early Sunrise", "Early summer", "Eating fresh"),
            ("Golden Lantern", "Midsummer", "Jam and tarts"), ("Harvest Moon", "Late summer", "Drying"),
            ("Orchard Blush", "Late summer", "Cool gardens")]
    widths = [0.4, 0.3, 0.3]
    for index, row in enumerate(rows):
        if index % 2 == 0:
            c.set_source_rgb(*(rgb("#F3DFD2") if index == 0 else rgb("#FFF1E9")))
            c.rectangle(MARGIN, w.y, WIDTH - 2 * MARGIN, 22)
            c.fill()
        x = MARGIN + 8
        for text, share in zip(row, widths):
            c.select_font_face(SANS, cairo.FONT_SLANT_NORMAL, cairo.FONT_WEIGHT_BOLD if index == 0 else cairo.FONT_WEIGHT_NORMAL)
            c.set_font_size(9.5)
            c.set_source_rgb(*INK)
            c.move_to(x, w.y + 15)
            c.show_text(text)
            x += (WIDTH - 2 * MARGIN) * share
        w.y += 22
    c.show_page()

    # 7: in the kitchen.
    w = chapter_header(c, 5, "In the kitchen", 7)
    w.heading("Apricot and almond tart", 13, before=6)
    w.paragraph("Serves eight. Halve and stone twelve ripe apricots. Line a tin with sweet pastry and bake it blind "
                "until pale gold.")
    w.label("You need", after=0)
    for item in ("12 ripe apricots", "1 sheet of sweet pastry", "100 g butter, soft", "100 g sugar", "2 eggs",
                 "100 g ground almonds", "A handful of flaked almonds"):
        w.paragraph(f"•  {item}", size=10.5, leading=1.45, after=0, justify=False)
    w.y += 8
    w.paragraph("Beat the butter and sugar until pale, then the eggs one at a time, and fold in the ground almonds. "
                "Spread the cream in the pastry case, press the apricot halves in, cut side up, and scatter the "
                "flaked almonds over them. Bake at 180 °C for about 40 minutes, until the filling is set and "
                "golden. Brush with warm apricot jam while it cools.", after=0)
    c.show_page()

    # The outline: chapters with their sections.
    for index, (title, sections) in enumerate(CHAPTERS):
        page = first_chapter_page + index
        parent = surface.add_outline(cairo.PDF_OUTLINE_ROOT, f"{index + 1}. {title}", f"page={page}",
                                     cairo.PDFOutlineFlags.OPEN if index < 2 else 0)
        for section in sections:
            surface.add_outline(parent, section, f"page={page}", 0)
    surface.finish()


SHORT_DOCUMENTS = [
    ("Northern Ridge trails.pdf", "Trails of the Northern Ridge", "Walks for every season", "#2E6A3F", False),
    ("Bread at home.pdf", "Bread at Home", "Notes from a year of baking", "#8F4D0B", None),
    ("Optics lecture notes.pdf", "Introduction to Optics", "Lecture notes, part one", "#2F4A7A", None),
    ("Garden plan 2027.pdf", "Community Garden Plan 2027", "Plots, paths and a calendar", "#5D6236", True),
    ("Budget 2027.pdf", "Household Budget 2027", "Twelve months at a glance", "#745944", None),
    ("City cycling routes.pdf", "Cycling Around the City", "Routes, parking and repairs", "#A2402A", None),
]


def short_document(path: Path, title: str, subtitle: str, color: str, picture):
    surface = cairo.PDFSurface(str(path), WIDTH, HEIGHT)
    surface.set_metadata(cairo.PDF_METADATA_TITLE, title)
    c = cairo.Context(surface)
    c.set_source_rgb(*rgb(color))
    c.paint()
    if picture is not None:
        place(c, painting(1000, 700, seed=len(title), evening=picture), 0, 0, WIDTH)
    else:
        c.set_source_rgba(1, 1, 1, 0.08)
        for index in range(7):
            c.arc(WIDTH * 0.85, HEIGHT * 0.18, 40 + index * 38, 0, 2 * math.pi)
            c.set_line_width(14)
            c.stroke()
    w = Writer(c, top=HEIGHT * 0.58)
    w.paragraph(title, SERIF, 28, 1.15, (1, 1, 1), bold=True, after=8, justify=False)
    w.paragraph(subtitle, SANS, 13, 1.4, (1, 0.93, 0.86), after=0, justify=False)
    c.show_page()
    c.set_source_rgb(1, 1, 1)
    c.paint()
    w = Writer(c, top=56)
    w.heading(title, 18, after=8)
    for _ in range(4):
        w.paragraph("These pages are made up for the pictures of this app's store listing. They show how a document "
                    "with headings and paragraphs reads on a phone, with clear type and a comfortable measure.")
    c.show_page()
    surface.finish()


# The fields of the form: name, label, what it holds, and where it is on the page, from its top left corner.
FORM_ROWS = [
    ("name", "Full name", "Ana Popescu", MARGIN, 150, WIDTH - 2 * MARGIN),
    ("email", "Email", "ana@example.org", MARGIN, 200, 196),
    ("phone", "Phone", "555 0142", MARGIN + 212, 200, WIDTH - 2 * MARGIN - 212),
    ("day", "Day", "12 June 2027", MARGIN, 250, 196),
    ("places", "Places", "2", MARGIN + 212, 250, WIDTH - 2 * MARGIN - 212),
]
FORM_CHECKS = [("prune", "Pruning in summer", True), ("harvest", "Picking and storing", True), ("bake", "Baking with apricots", False)]
FIELD_HEIGHT, BOX = 24, 14
SIGNATURE_PLACE = (MARGIN, 462, 220, 58)


def form(path: Path):
    """A sign-up form: drawn by cairo, its fields added behind that as an update of the file."""
    surface = cairo.PDFSurface(str(path), WIDTH, HEIGHT)
    # With a plain list of objects, which the update can go on from.
    surface.restrict_to_version(cairo.PDFVersion.VERSION_1_4)
    surface.set_metadata(cairo.PDF_METADATA_TITLE, "Workshop sign-up")
    c = cairo.Context(surface)
    c.set_source_rgb(*rgb("#FFF1E9"))
    c.rectangle(0, 0, WIDTH, 108)
    c.fill()
    w = Writer(c, top=26)
    w.label("The Apricot Orchard", color=ACCENT)
    w.heading("Workshop sign-up", 22, after=2)
    w.paragraph("A day among the trees, from pruning to the first tart.", SANS, 9.5, 1.4, MUTED, after=0, justify=False)
    for _, label, _, x, y, _ in FORM_ROWS:
        Writer(c, x, 200, y - 15).label(label, 8)
    Writer(c, MARGIN, 300, 296).label("I would like to join", 8)
    for index, (_, label, _) in enumerate(FORM_CHECKS):
        Writer(c, MARGIN + 24, 300, 315 + index * 24).paragraph(label, SANS, 10.5, 1.2, justify=False)
    x, y, width, height = SIGNATURE_PLACE
    Writer(c, x, 200, y - 28).label("Signature", 8)
    c.set_source_rgb(*MUTED)
    c.rectangle(x, y + height, width, 0.8)
    c.fill()
    Writer(c, MARGIN, WIDTH - 2 * MARGIN, 538).paragraph(
        "Bring gloves and a hat. Tools, lunch and as many apricots as you can eat are there.", SANS, 8.5, 1.4, MUTED, justify=False
    )
    c.show_page()
    surface.finish()
    add_fields(path)


def add_fields(path: Path):
    data = path.read_bytes()

    def dictionary(number):
        start = data.index(b"\n%d 0 obj" % number)
        return data[data.index(b"<<", start):data.index(b"endobj", start)].rstrip()

    page = int(re.search(rb"(\d+) 0 obj\s*<< /Type /Page\b(?!s)", data).group(1))
    root = int(re.search(rb"/Root (\d+) 0 R", data).group(1))
    body, catalog = dictionary(page), dictionary(root)
    size = int(re.search(rb"/Size (\d+)", data).group(1))
    before = int(data.rsplit(b"startxref", 1)[1].split()[0])

    def rect(x, y, width, height):
        return f"[{x} {HEIGHT - y - height} {x + width} {HEIGHT - y}]"

    colors = "/BG [1 0.98 0.965] /BC [0.85 0.76 0.7]"
    objects = {}
    fields = []
    for name, label, value, x, y, width in FORM_ROWS:
        number = size + len(objects)
        fields.append(number)
        objects[number] = (f"<< /Type /Annot /Subtype /Widget /FT /Tx /T ({name}) /TU ({label}) /V ({value}) /F 4 /MK << {colors} >> /BS << /W 0.8 >> "
                           f"/DA (/Helv 11 Tf 0.13 0.1 0.08 rg) /Rect {rect(x, y, width, FIELD_HEIGHT)} >>").encode()
    for index, (name, label, on) in enumerate(FORM_CHECKS):
        state = "/Yes" if on else "/Off"
        number = size + len(objects)
        fields.append(number)
        objects[number] = (f"<< /Type /Annot /Subtype /Widget /FT /Btn /T ({name}) /TU ({label}) /V {state} /AS {state} "
                           f"/F 4 /MK << {colors} /CA (4) >> /DA (/ZaDb 0 Tf 0.56 0.3 0.04 rg) /AP << /N << /Yes {size + 100} 0 R /Off {size + 101} 0 R >> >> "
                           f"/Rect {rect(MARGIN, 317 + index * 24, BOX, BOX)} >>").encode()
    number = size + len(objects)
    fields.append(number)
    objects[number] = f"<< /Type /Annot /Subtype /Widget /FT /Sig /T (signature) /TU (Signature) /F 4 /Rect {rect(*SIGNATURE_PLACE)} >>".encode()
    box = f"0.99 0.97 0.95 rg 0.85 0.76 0.7 RG 0.8 w 0.4 0.4 {BOX - 0.8} {BOX - 0.8} re B"
    for offset, drawing in ((100, f"{box} 0.56 0.3 0.04 RG 1.8 w 1 J 1 j 3.4 7 m 6 4.4 l 10.8 10 l S"), (101, box)):
        objects[size + offset] = (f"<< /Type /XObject /Subtype /Form /BBox [0 0 {BOX} {BOX}] /Length {len(drawing)} >>\n"
                                  f"stream\n{drawing}\nendstream").encode()
    references = " ".join(f"{field} 0 R" for field in fields)
    objects[page] = body[:-2] + f"/Annots [{references}] >>".encode()
    objects[root] = catalog[:-2] + (
        f"/AcroForm << /Fields [{references}] /DA (/Helv 11 Tf 0 g) /DR << /Font << "
        "/Helv << /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >> "
        "/ZaDb << /Type /Font /Subtype /Type1 /BaseFont /ZapfDingbats >> >> >> >> >>").encode()
    offsets = {}
    for number, content in sorted(objects.items()):
        offsets[number] = len(data)
        data += b"%d 0 obj\n%s\nendobj\n" % (number, content)
    xref = len(data)
    data += b"xref\n" + b"".join(b"%d 1\n%010d 00000 n \n" % item for item in sorted(offsets.items()))
    data += b"trailer\n<< /Size %d /Root %d 0 R /Prev %d >>\nstartxref\n%d\n%%%%EOF\n" % (size + 102, root, before, xref)
    path.write_bytes(data)


def letter(path: Path):
    surface = cairo.PDFSurface(str(path), WIDTH, HEIGHT)
    surface.set_metadata(cairo.PDF_METADATA_TITLE, "Letter")
    c = cairo.Context(surface)
    w = Writer(c, top=40)
    for line in ("Ana Popescu", "14 Orchard Lane, Northfield", "ana@example.org", "+1 555 0142 368"):
        w.paragraph(line, SANS, 10, 1.45, INK, bold=line == "Ana Popescu", after=0, justify=False)
    w.y += 20
    w.paragraph("12 March 2027", SERIF, 11, 1.4, MUTED, after=14, justify=False)
    w.heading("Repairs to the kitchen window", 15, after=8)
    for text in (
        "Dear Mr. Marin,",
        "The window in the kitchen no longer closes, and rain has come in twice this month. The frame is swollen on the "
        "left side, and the lock does not reach its plate any more.",
        "Please send someone to repair it before the end of the month. I am at home on most afternoons. To agree on a day, "
        "call me on +1 555 0142 368 or write to ana@example.org.",
        "If it helps, my neighbour Radu Marin, on the second floor, has a key and can let the carpenter in. His number is "
        "+1 555 0177 204.",
        "The rent for March was paid on the first, from the account that ends in 4471.",
        "Thank you for your help,",
    ):
        w.paragraph(text, SERIF, 11, 1.5, after=8)
    w.y += 6
    w.paragraph("Ana Popescu", SERIF, 12, 1.4, italic=True, after=0, justify=False)
    c.show_page()
    surface.finish()


def main() -> int:
    if len(sys.argv) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    folder = Path(sys.argv[1])
    folder.mkdir(parents=True, exist_ok=True)
    orchard(folder / "The Apricot Orchard.pdf")
    for name, title, subtitle, color, picture in SHORT_DOCUMENTS:
        short_document(folder / name, title, subtitle, color, picture)
    form(folder / "Workshop sign-up.pdf")
    letter(folder / "Letter to the landlord.pdf")
    for path in sorted(folder.glob("*.pdf")):
        print(path)
    return 0


if __name__ == "__main__":
    sys.exit(main())
