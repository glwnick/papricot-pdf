#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Checks the Google Play listing (docs/STORE.md, store/) against Google Play's limits before it is uploaded.

Google Play refuses texts over its limits and pictures of the wrong size, and its metadata policy forbids naming
other products; the privacy policy must keep saying what the app's About screen says.
Google Play also forbids leading people to a payment outside its billing, donations included, through any page the app
or its listing links to; the About screen and the website link to this repository, so it never asks for money.

    python3 -I scripts/check-store-listing.py              check the listing in this repository
    python3 -I scripts/check-store-listing.py --self-test  prove the checks catch what they should
"""
import re
import struct
import sys
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TITLE_LIMIT, SHORT_LIMIT, FULL_LIMIT = 30, 80, 4000
# The project's writing rule forbids the long dash; built from its code point so this file never holds it.
LONG_DASH = chr(0x2014)
# Products and companies the listing must not name (Google Play's metadata policy; PLAN.md section 11).
OTHER_BRANDS = [
    # Common words that are also product names (Word, Drive, Pixel) are left out: their companies are listed instead.
    "adobe", "acrobat", "google", "dropbox", "onedrive", "samsung", "xodo", "foxit", "kindle", "microsoft", "apple",
    "iphone", "mupdf", "talkback",
]
# Screenshots: Google Play takes 2 to 8 per device type, sides 320 to 3840 pixels, the long side at most twice the
# short one; at least 1080 pixels on the short side makes them eligible for its larger placements.
SCREENSHOT_SETS = {"phone": (2, 8), "tablet": (2, 8)}


def field(listing: str, name: str) -> str:
    """The text after a `**name:**` label: the rest of its line, or the paragraphs up to the next label or heading."""
    marker = f"**{name}:**"
    if marker not in listing:
        raise ValueError(f"docs/STORE.md has no {marker}")
    text = listing.split(marker, 1)[1]
    text = re.split(r"\n\*\*|\n## ", text, maxsplit=1)[0]
    return text.strip()


def captions(listing: str) -> list[str]:
    return re.findall(r"^\d+\. (.+)$", field(listing, "Screenshot captions"), flags=re.MULTILINE)


def text_problems(listing: str) -> list[str]:
    problems = []
    title, short, full = (field(listing, n) for n in ("Title", "Short description", "Full description"))
    for name, text, limit in (("title", title, TITLE_LIMIT), ("short description", short, SHORT_LIMIT),
                              ("full description", full, FULL_LIMIT)):
        if not 0 < len(text) <= limit:
            problems.append(f"the {name} is {len(text)} characters; Google Play takes 1 to {limit}")
    if not title.startswith("Papricot"):
        problems.append("the title does not start with the app's name")
    for name, text in (("title", title), ("short description", short), ("full description", full),
                       ("screenshot captions", "\n".join(captions(listing)))):
        for brand in OTHER_BRANDS:
            if re.search(rf"\b{brand}\b", text, flags=re.IGNORECASE):
                problems.append(f"{name}: names another product: {brand}")
        if LONG_DASH in text:
            problems.append(f"{name}: has a long dash; use a plain dash")
    if not 2 <= len(captions(listing)) <= 8:
        problems.append(f"{len(captions(listing))} screenshot captions; Google Play shows 2 to 8 screenshots")
    return problems


def png_info(data: bytes) -> tuple[int, int, bool]:
    """Width, height, and whether the PNG can hold transparency (an alpha channel or a transparency chunk)."""
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError("not a PNG")
    width, height, _, color_type = struct.unpack(">IIBB", data[16:26])
    return width, height, color_type in (4, 6) or b"tRNS" in data


def picture_problems(store: Path, caption_count: int) -> list[str]:
    problems = []

    def check(path: Path, sizes, alpha_allowed: bool, max_bytes: int) -> None:
        name = path.relative_to(store.parent)
        if not path.is_file():
            problems.append(f"{name} is missing")
            return
        data = path.read_bytes()
        try:
            width, height, alpha = png_info(data)
        except ValueError as error:
            problems.append(f"{name}: {error}")
            return
        if not sizes(width, height):
            problems.append(f"{name} is {width} x {height}, a size Google Play does not take")
        if alpha and not alpha_allowed:
            problems.append(f"{name} has transparency, which Google Play refuses here")
        if len(data) > max_bytes:
            problems.append(f"{name} is {len(data)} bytes, over Google Play's {max_bytes}")

    check(store / "icon_512.png", lambda w, h: (w, h) == (512, 512), True, 1024 * 1024)
    check(store / "feature_graphic.png", lambda w, h: (w, h) == (1024, 500), False, 15 * 1024 * 1024)

    def screenshot(w: int, h: int) -> bool:
        return 1080 <= min(w, h) and max(w, h) <= 3840 and max(w, h) <= 2 * min(w, h)

    for kind, (low, high) in SCREENSHOT_SETS.items():
        shots = sorted((store / "screenshots" / kind).glob("*.png"))
        if len(shots) != caption_count or not low <= len(shots) <= high:
            problems.append(f"store/screenshots/{kind} has {len(shots)} screenshots, not one per caption ({caption_count})")
        for shot in shots:
            check(shot, screenshot, False, 8 * 1024 * 1024)
    return problems


def privacy_problems(policy: str, about: str) -> list[str]:
    """The policy and the About screen's privacy statement must agree on the promises a user relies on."""
    problems = []
    if not re.search(r"^Last updated: \d{1,2} [A-Z][a-z]+ \d{4}$", policy, flags=re.MULTILINE):
        problems.append("docs/PRIVACY.md has no 'Last updated: <day> <Month> <year>' line")
    for promise, policy_words, about_words in (
        ("no internet", "no permission to use the internet", "cannot use the internet"),
        ("no ads", "no ads", "shows no ads"),
        ("collects nothing", "collects no personal data", "collects nothing"),
        ("no cloud backup", "cloud backup", "cloud backups"),
        ("crash reports stay", "crash reports", "crash reports"),
    ):
        if policy_words.lower() not in policy.lower():
            problems.append(f"docs/PRIVACY.md no longer says '{policy_words}' ({promise})")
        if about_words.lower() not in about.lower():
            problems.append(f"the About screen no longer says '{about_words}' ({promise})")
    return problems


# What GitHub reads to show a Sponsor button: FUNDING.yml in any of these folders.
FUNDING_FILES = [".github/FUNDING.yml", "FUNDING.yml", "docs/FUNDING.yml"]
# Words that ask for money on the repository's front page, which About and gn33.eu/papricot/ open.
PAYMENT_WORDS = re.compile(r"donat|sponsor|ko-?fi|paypal|patreon|liberapay|buymeacoffee|open ?collective", re.I)


def payment_problems(root: Path) -> list[str]:
    """Nothing the app or its listing links to may lead to a payment (docs/adr/0032-play-release.md)."""
    problems = [f"{name} would show a Sponsor button on the repository" for name in FUNDING_FILES
                if (root / name).exists()]
    readme = root / "README.md"
    if readme.exists() and (found := PAYMENT_WORDS.search(readme.read_text(encoding="utf-8"))):
        problems.append(f"README.md asks for money ('{found.group(0)}'), and the app links to it")
    return problems


def png(width: int, height: int, color_type: int) -> bytes:
    def chunk(kind: bytes, body: bytes) -> bytes:
        return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body))
    channels = {2: 3, 6: 4}[color_type]
    rows = b"".join(b"\x00" + b"\x00" * width * channels for _ in range(height))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, color_type, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))


def self_test() -> None:
    import tempfile
    good = ("**Title:** Papricot: Reader\n\n**Short description:** Short.\n\n**Full description:**\n\nText.\n\n"
            "**Screenshot captions:**\n\n1. One\n2. Two\n\n## Play Console answers\n")
    assert text_problems(good) == [], text_problems(good)
    assert any("title is 41" in p for p in text_problems(good.replace("Papricot: Reader", "Papricot: " + "x" * 31)))
    assert any("names another product: adobe" in p for p in text_problems(good.replace("Text.", "Better than Adobe.")))
    assert not text_problems(good.replace("Text.", "Maple trees.")), "a brand inside a word is not a brand"
    assert any("long dash" in p for p in text_problems(good.replace("Text.", f"A {LONG_DASH} B.")))
    assert any("screenshot captions" in p for p in text_problems(good.replace("2. Two\n", "")))
    assert any("start with" in p for p in text_problems(good.replace("Papricot: Reader", "Reader")))
    with tempfile.TemporaryDirectory() as temporary:
        store = Path(temporary) / "store"
        for kind in SCREENSHOT_SETS:
            (store / "screenshots" / kind).mkdir(parents=True)
            for index in (1, 2):
                (store / "screenshots" / kind / f"{index}.png").write_bytes(png(1080, 1920, 2))
        (store / "icon_512.png").write_bytes(png(512, 512, 6))
        (store / "feature_graphic.png").write_bytes(png(1024, 500, 2))
        assert picture_problems(store, 2) == [], picture_problems(store, 2)
        assert any("one per caption" in p for p in picture_problems(store, 3))
        (store / "feature_graphic.png").write_bytes(png(1024, 500, 6))
        assert any("transparency" in p for p in picture_problems(store, 2))
        (store / "feature_graphic.png").write_bytes(png(1024, 512, 2))
        assert any("1024 x 512" in p for p in picture_problems(store, 2))
        (store / "screenshots" / "phone" / "1.png").write_bytes(png(1080, 2400, 2))
        assert any("1080 x 2400" in p for p in picture_problems(store, 2))
        (store / "icon_512.png").unlink()
        assert any("icon_512.png is missing" in p for p in picture_problems(store, 2))
    policy = ("Last updated: 9 December 2026\nno permission to use the internet. no ads. collects no personal data. "
              "cloud backup. crash reports.")
    about = "cannot use the internet. shows no ads. collects nothing. cloud backups. crash reports."
    assert privacy_problems(policy, about) == [], privacy_problems(policy, about)
    assert any("no ads" in p for p in privacy_problems(policy.replace("no ads", "some ads"), about))
    assert any("Last updated" in p for p in privacy_problems(policy.replace("9 December", "December"), about))
    with tempfile.TemporaryDirectory() as temporary:
        root = Path(temporary)
        (root / "README.md").write_text("# Papricot\n\nA PDF reader. Contributions are welcome.\n")
        assert payment_problems(root) == [], payment_problems(root)
        (root / ".github").mkdir()
        (root / ".github/FUNDING.yml").write_text("github: someone\n")
        assert any("Sponsor button" in p for p in payment_problems(root))
        (root / ".github/FUNDING.yml").unlink()
        (root / "README.md").write_text("# Papricot\n\nBuy me a coffee on Ko-fi.\n")
        assert any("Ko-fi" in p for p in payment_problems(root))
    print("OK    store listing check self-test")


def main() -> int:
    if sys.argv[1:] == ["--self-test"]:
        self_test()
        return 0
    if sys.argv[1:]:
        print(__doc__, file=sys.stderr)
        return 2
    listing = (ROOT / "docs/STORE.md").read_text(encoding="utf-8")
    policy = (ROOT / "docs/PRIVACY.md").read_text(encoding="utf-8")
    about = (ROOT / "feature/settings/src/main/res/values/strings.xml").read_text(encoding="utf-8")
    problems = text_problems(listing) + picture_problems(ROOT / "store", len(captions(listing)))
    problems += privacy_problems(policy, about) + payment_problems(ROOT)
    for problem in problems:
        print(f"FAIL  {problem}", file=sys.stderr)
    if problems:
        return 1
    title, short, full = (field(listing, n) for n in ("Title", "Short description", "Full description"))
    print(f"OK    store listing: title {len(title)}/{TITLE_LIMIT}, short {len(short)}/{SHORT_LIMIT}, "
          f"full {len(full)}/{FULL_LIMIT} characters, {len(captions(listing))} screenshots per device type")
    return 0


if __name__ == "__main__":
    sys.exit(main())
