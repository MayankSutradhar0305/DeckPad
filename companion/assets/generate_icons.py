"""Generates multi-resolution DeckPad desktop (.ico) and tray (.png) icons."""
import math
import os
import sys
from PIL import Image, ImageDraw

if getattr(sys, "frozen", False):
    ASSETS_DIR = os.path.join(
        os.environ.get("LOCALAPPDATA") or os.path.expanduser("~"),
        "DeckPad",
        "assets",
    )
else:
    ASSETS_DIR = os.path.dirname(os.path.abspath(__file__))


def render_deckpad_icon(size: int = 256, active: bool = True, connected: bool = False) -> Image.Image:
    # Oversample 2x for crisp anti-aliased geometry
    s = size * 2
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)

    pad = int(s * 0.05)
    box = (pad, pad, s - pad, s - pad)
    rad = int(s * 0.21)

    accent = (0, 229, 255, 255) if active else (110, 120, 140, 255)
    border = (0, 229, 255, 210) if active else (75, 85, 105, 200)
    bg = (7, 10, 16, 255)

    # Outer squircle background & glowing rim
    d.rounded_rectangle(box, radius=rad, fill=bg, outline=border, width=max(2, s // 32))

    # Inner trackpad bevel box
    tp_l = int(s * 0.16)
    tp_t = int(s * 0.17)
    tp_r = int(s * 0.84)
    tp_b = int(s * 0.69)
    tp_r_rad = int(s * 0.08)
    d.rounded_rectangle((tp_l, tp_t, tp_r, tp_b), radius=tp_r_rad, fill=(3, 5, 9, 255), outline=(28, 42, 64, 255), width=max(1, s // 64))

    # Glowing corner L-brackets on touchpad
    b_ins = int(s * 0.20)
    b_len = int(s * 0.10)
    bw = max(2, s // 38)
    # Top-left
    d.line((b_ins, tp_t + int(s * 0.04) + b_len, b_ins, tp_t + int(s * 0.04), b_ins + b_len, tp_t + int(s * 0.04)), fill=accent, width=bw, joint="curve")
    # Top-right
    bx_r = s - b_ins
    by_t = tp_t + int(s * 0.04)
    d.line((bx_r - b_len, by_t, bx_r, by_t, bx_r, by_t + b_len), fill=accent, width=bw, joint="curve")
    # Bottom-left
    by_b = tp_b - int(s * 0.04)
    d.line((b_ins, by_b - b_len, b_ins, by_b, b_ins + b_len, by_b), fill=accent, width=bw, joint="curve")
    # Bottom-right
    d.line((bx_r - b_len, by_b, bx_r, by_b, bx_r, by_b - b_len), fill=accent, width=bw, joint="curve")

    # Center glowing halo / touch point
    cx, cy = s // 2, (tp_t + tp_b) // 2
    r_outer = max(3, int(s * 0.115))
    r_inner = max(2, int(s * 0.055))
    halo_col = (0, 229, 255, 58) if active else (110, 120, 140, 42)
    d.ellipse((cx - r_outer, cy - r_outer, cx + r_outer, cy + r_outer), fill=halo_col, outline=accent, width=max(1, s // 58))
    d.ellipse((cx - r_inner, cy - r_inner, cx + r_inner, cy + r_inner), fill=accent)

    # Bottom dual mouse buttons
    btn_t = int(s * 0.74)
    btn_b = int(s * 0.86)
    gap = max(2, int(s * 0.03))
    mid = s // 2
    btn_rad = max(2, int(s * 0.04))
    btn_fill = (16, 24, 38, 255)
    d.rounded_rectangle((tp_l, btn_t, mid - gap, btn_b), radius=btn_rad, fill=btn_fill, outline=(36, 52, 78, 255), width=max(1, s // 72))
    d.rounded_rectangle((mid + gap, btn_t, tp_r, btn_b), radius=btn_rad, fill=btn_fill, outline=(36, 52, 78, 255), width=max(1, s // 72))

    # Optional status LED dot in top-right when connected or off
    if connected or not active:
        led_col = (34, 197, 94, 255) if connected else (239, 68, 68, 255)
        lr = max(3, int(s * 0.055))
        lx, ly = int(s * 0.81), int(s * 0.19)
        d.ellipse((lx - lr, ly - lr, lx + lr, ly + lr), fill=led_col, outline=(7, 10, 16, 255), width=max(1, s // 64))

    return img.resize((size, size), Image.Resampling.LANCZOS)


def ensure_assets() -> tuple[str, str, str]:
    os.makedirs(ASSETS_DIR, exist_ok=True)
    ico_path = os.path.join(ASSETS_DIR, "deckpad.ico")
    png_on_path = os.path.join(ASSETS_DIR, "deckpad.png")
    png_off_path = os.path.join(ASSETS_DIR, "deckpad_off.png")

    on_256 = render_deckpad_icon(256, active=True, connected=False)
    off_64 = render_deckpad_icon(64, active=False, connected=False)
    on_256.save(png_on_path, format="PNG")
    off_64.save(png_off_path, format="PNG")

    sizes = [(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)]
    on_256.save(ico_path, format="ICO", sizes=sizes)
    return ico_path, png_on_path, png_off_path


if __name__ == "__main__":
    print(ensure_assets())
