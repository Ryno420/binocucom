# Builds the Binocucom adaptive launcher icon layers (background + foreground)
# and splash-screen foreground. Run: python -B art/make_icon.py (needs Pillow)
import math
from pathlib import Path

from PIL import Image, ImageDraw, ImageEnhance, ImageFilter

ART = Path(__file__).resolve().parent
MIPMAP = ART.parent / 'app/app/src/main/res/mipmap-xxxhdpi'
OUT_BG = MIPMAP / 'ic_launcher_bg.png'
OUT_FG = MIPMAP / 'ic_launcher_fg.png'
OUT_PREVIEW = ART / 'icon_preview.png'

bg_src = Image.open(ART / 'ryno-bg.png').convert('RGB')
logo = Image.open(ART / 'ryno-logo.png').convert('RGB')
tex = logo.crop((40, 270, 360, 600)).resize((1280, 1320), Image.LANCZOS)
bg = bg_src.crop((50, 190, 570, 710)).resize((432, 432), Image.LANCZOS)
# Background left untouched, same crop as ParzP's icon, so the two apps match.

# Bold geometric B outline in the zoomed-logo coordinate space: spine + two circular bowls.
upper_bowl = [
    (448 + 244 * math.cos(math.radians(g)), 393 + 244 * math.sin(math.radians(g)))
    for g in range(-90, 62, 2)
]
lower_bowl = [
    (468 + 266 * math.cos(math.radians(g)), 852 + 266 * math.sin(math.radians(g)))
    for g in range(-64, 91, 2)
]
face = [(124, 149)] + upper_bowl + [(542, 608)] + lower_bowl + [(124, 1118)]

dx, dy = 132, 88                      # drop shadow offset (matches ParzP)
N = 1728                              # draw at 4x the 432 px adaptive layer
# Keep letter + shadow comfortably inside the 66% adaptive/splash safe zone.
s = (200 * 4) / (1208 - 147)  # same letter size as ParzP's P
cx, cy = (124 + 734) / 2, (149 + 1118) / 2


def T(p, a=0, b=0):
    return (N / 2 + (p[0] + a - cx) * s, N / 2 + (p[1] + b - cy) * s)


def mask_poly(pts):
    m = Image.new('L', (N, N), 0)
    ImageDraw.Draw(m).polygon(pts, fill=255)
    return m


def circle_box(x, y, r):
    return [*T((x - r, y - r)), *T((x + r, y + r))]


def alpha_paste(dst_rgba: Image.Image, rgb: tuple[int, int, int], mask_l: Image.Image) -> None:
    solid = Image.new('RGBA', dst_rgba.size, (*rgb, 255))
    solid.putalpha(mask_l)
    dst_rgba.alpha_composite(solid)


# Build transparent RGBA foreground layer (works for both adaptive icon and Android 12+ splash).
fg = Image.new('RGBA', (N, N), (0, 0, 0, 0))

shadow = mask_poly([T(p, dx, dy) for p in face])
front = mask_poly([T(p) for p in face])

# Outer neon green glow + deep navy drop shadow (exact RYNO treatment).
glow = shadow.filter(ImageFilter.MaxFilter(25)).filter(ImageFilter.GaussianBlur(22))
alpha_paste(fg, (30, 255, 60), glow)
alpha_paste(fg, (6, 6, 78), shadow)

# Emerald galaxy texture masked to the front B silhouette.
x0, y0 = T((124, 149))
x1, y1 = T((734, 1118))
t = tex.crop((130, 153, 560, 655)).resize((round(x1 - x0) + 6, round(y1 - y0) + 6), Image.LANCZOS)
tex_rgba = Image.new('RGBA', (N, N), (0, 0, 0, 0))
tex_rgba.paste(t.convert('RGBA'), (round(x0) - 3, round(y0) - 3))
tex_rgba.putalpha(front)
fg.alpha_composite(tex_rgba)

# Binoculars integrated inside the B:
# Symmetric twin circular eyepieces in the upper & lower bowls + center bridge & focus wheel.
BINO_X = 438
U_Y, L_Y = 398, 846
R_OUT, R_IN, R_GLASS = 158, 120, 86   # thicker navy barrel + bright rim so lenses survive 48 px

bino = Image.new('L', (N, N), 0)
bd = ImageDraw.Draw(bino)

for ly in (U_Y, L_Y):
    bd.ellipse(circle_box(BINO_X, ly, R_OUT), fill=255)
    bd.ellipse(circle_box(BINO_X, ly, R_IN), fill=0)
    bd.ellipse(circle_box(BINO_X, ly, R_GLASS), fill=255)

# Crisp neon rim between the barrel and the glass (was see-through texture, which smeared when small).
rim = Image.new('L', (N, N), 0)
rd = ImageDraw.Draw(rim)
for ly in (U_Y, L_Y):
    rd.ellipse(circle_box(BINO_X, ly, R_IN), fill=255)
    rd.ellipse(circle_box(BINO_X, ly, R_GLASS), fill=0)

# Center bridge + knurled focus wheel linking the two binocular barrels.
mid_y = (U_Y + L_Y) / 2
bd.rounded_rectangle(
    [*T((BINO_X - 42, U_Y + R_OUT - 22)), *T((BINO_X + 42, L_Y - R_OUT + 22))],
    radius=round(18 * s),
    fill=255,
)
bd.rounded_rectangle(
    [*T((BINO_X - 92, mid_y - 40)), *T((BINO_X + 92, mid_y + 40))],
    radius=round(18 * s),
    fill=255,
)

# Neon green halo + deep navy binocular silhouette (matching ParzP's play-ring treatment).
bino_halo = bino.filter(ImageFilter.MaxFilter(11)).filter(ImageFilter.GaussianBlur(12))
alpha_paste(fg, (30, 255, 60), bino_halo)
alpha_paste(fg, (6, 6, 78), bino)
alpha_paste(fg, (30, 255, 60), rim)

# Subtle glowing emerald-cyan lens glints inside each eyepiece so they read unmistakably as optics.
glint = Image.new('L', (N, N), 0)
gd = ImageDraw.Draw(glint)
for ly in (U_Y, L_Y):
    arc_r = R_GLASS * 0.62
    gd.arc(
        circle_box(BINO_X, ly, arc_r),
        start=205,
        end=265,
        fill=255,
        width=max(4, round(15 * s)),
    )
    gd.ellipse(circle_box(BINO_X + R_GLASS * 0.28, ly + R_GLASS * 0.28, R_GLASS * 0.14), fill=180)

alpha_paste(fg, (130, 255, 195), glint)

# Subtle knurling ticks on the focus wheel
dial = Image.new('L', (N, N), 0)
dd = ImageDraw.Draw(dial)
for offset in (-52, -26, 0, 26, 52):
    dd.rounded_rectangle(
        [*T((BINO_X + offset - 5, mid_y - 18)), *T((BINO_X + offset + 5, mid_y + 18))],
        radius=round(4 * s),
        fill=190,
    )
alpha_paste(fg, (52, 215, 156), dial)

# Save adaptive layers (432x432) and composite preview
MIPMAP.mkdir(parents=True, exist_ok=True)
bg.save(OUT_BG, optimize=True)
fg_432 = fg.resize((432, 432), Image.LANCZOS)
fg_432.save(OUT_FG, optimize=True)

preview = bg.convert('RGBA')
preview.alpha_composite(fg_432)
preview.convert('RGB').save(OUT_PREVIEW, optimize=True)
print(f"Saved {OUT_BG}, {OUT_FG}, and {OUT_PREVIEW}")
