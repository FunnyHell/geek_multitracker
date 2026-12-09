"""Рисует значок Yearbook (те же столбики, что в ic_launcher_foreground.xml) в PNG и ICO.
Та же геометрия повторена в desktopDaemon/.../AppIcon.kt для значка в трее. Запуск: python tools/make_icons.py"""
import sys
from pathlib import Path
from PIL import Image, ImageDraw

BG = (0x1B, 0x1E, 0x2A, 255)
# (x0, высота) в долях стороны; ширина столбика 0.12, основание 0.765
BARS = [(0.18, 0.27, (0x6C, 0x8E, 0xF5)), (0.353, 0.43, (0x3D, 0xDC, 0x97)), (0.527, 0.33, (0xFF, 0x7A, 0xA8)), (0.70, 0.53, (0xFF, 0xC8, 0x57))]
W, BASE, RADIUS = 0.12, 0.765, 0.22

def render(n: int) -> Image.Image:
    s = n * 8  # сглаживание: рисуем крупно и уменьшаем
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle([0, 0, s - 1, s - 1], radius=int(RADIUS * s), fill=BG)
    for x0, h, c in BARS:
        d.rounded_rectangle([x0 * s, (BASE - h) * s, (x0 + W) * s, BASE * s], radius=int(0.025 * s), fill=c + (255,))
    return img.resize((n, n), Image.LANCZOS)

root = Path(sys.argv[1] if len(sys.argv) > 1 else ".")
render(512).save(root / "composeApp/icons/yearbook.png")
render(256).save(root / "composeApp/src/desktopMain/resources/yearbook.png")
render(256).save(root / "composeApp/icons/yearbook.ico", sizes=[(16, 16), (20, 20), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)])
print("ok")
