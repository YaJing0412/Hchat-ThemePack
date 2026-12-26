"""生成 Aurora 极光主题包（.hctheme.zip）。

取色来源：Figma 参考稿（Untitled / 渐变卡片）卡片四角与中心采样：
  TL #DA7FB7（粉紫） TR #F48A76（珊瑚橙） BL #8EA8EF（长春花蓝） BR #D39ED0（兰花粉） 中心 #D282BE

用法：python build_aurora.py
输出：
  app/src/main/assets/themes/aurora.hctheme.zip           （内置进 APK）
  ../../Hchat-主题包-交接/themes/aurora.hctheme.zip        （独立 zip 交付）
  ../../Hchat-主题包-交接/themes/aurora/theme.json + assets/（散装热加载目录）

依赖 Pillow（仅构建期用，运行时不需要）。
"""
import io
import math
import shutil
import zipfile
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter

ROOT = Path(__file__).resolve().parent
REPO = ROOT.parent.parent
OUT = REPO / "app" / "src" / "main" / "assets" / "themes" / "aurora.hctheme.zip"
DELIVER = REPO.parent.parent / "Hchat-主题包-交接" / "themes"

# ---- 参考稿采样色（sRGB） ----
TL = (218, 127, 183)      # #DA7FB7
TR = (244, 138, 118)      # #F48A76
BL = (142, 168, 239)      # #8EA8EF
BR = (211, 158, 208)      # #D39ED0
CENTER = (226, 120, 190)  # #E278BE

# 向白色提亮比例：保留粉彩色相，同时让深色文字 >7:1 对比度（再叠 30% 白底衬）
LIGHTEN = 0.25
W, H = 1080, 2340
LW, LH = 216, 468  # 低分辨率网格生成后 LANCZOS 放大，平滑无噪点


def lerp(a, b, t):
    return (a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t)


def build_wallpaper() -> Image.Image:
    base = Image.new("RGB", (LW, LH))
    px = base.load()
    for y in range(LH):
        v = y / (LH - 1)
        for x in range(LW):
            u = x / (LW - 1)
            top = lerp(TL, TR, u)
            bot = lerp(BL, BR, u)
            c = lerp(top, bot, v)

            # 中心偏上的粉紫主光（对齐参考稿中心 #D282BE）
            dx = (u - 0.50) / 0.62
            dy = (v - 0.44) / 0.58
            w = math.exp(-(dx * dx + dy * dy) * 1.7) * 0.44
            c = lerp(c, CENTER, w)

            # 两条极光斜向柔光带（增加流动感）
            band1 = math.exp(-((v - 0.30 - 0.16 * math.sin(u * 3.2 + 0.4)) / 0.07) ** 2) * 0.10
            band2 = math.exp(-((v - 0.68 - 0.13 * math.sin(u * 2.7 + 1.4)) / 0.085) ** 2) * 0.09
            c = lerp(c, (255, 246, 255), min(1.0, band1 + band2))

            # 整体提亮为粉彩（保留色相层次）
            c = lerp(c, (255, 255, 255), LIGHTEN)
            px[x, y] = tuple(max(0, min(255, int(round(v2)))) for v2 in c)

    rgba = base.convert("RGBA")

    # 柔焦光斑（bokeh）：大块柔光 + 少量半透明圆斑，营造梦境极光质感
    glow = Image.new("RGBA", (LW, LH), (0, 0, 0, 0))
    gd = ImageDraw.Draw(glow)

    def blob(cx, cy, r, color, alpha):
        x, y, rad = cx * LW, cy * LH, r * LW
        gd.ellipse((x - rad, y - rad, x + rad, y + rad), fill=color + (alpha,))

    blob(0.16, 0.12, 0.30, (255, 235, 250), 78)   # 左上粉白柔光
    blob(0.88, 0.20, 0.26, (255, 214, 190), 70)   # 右上珊瑚暖光
    blob(0.12, 0.72, 0.30, (206, 222, 255), 72)   # 左下长春花蓝柔光
    blob(0.86, 0.82, 0.28, (255, 222, 246), 76)   # 右下兰花粉柔光
    blob(0.50, 0.50, 0.22, (255, 240, 250), 42)   # 中心柔光
    glow = glow.filter(ImageFilter.GaussianBlur(20))
    rgba = Image.alpha_composite(rgba, glow)

    # 少量细圆光斑（虚化 bokeh），只点缀边缘区域避免干扰文字
    bokeh = Image.new("RGBA", (LW, LH), (0, 0, 0, 0))
    bd = ImageDraw.Draw(bokeh)
    for cx, cy, r, a in [
        (0.10, 0.28, 0.070, 46), (0.90, 0.34, 0.055, 42), (0.20, 0.62, 0.050, 40),
        (0.80, 0.60, 0.075, 46), (0.34, 0.90, 0.060, 38), (0.68, 0.13, 0.048, 36),
        (0.92, 0.52, 0.036, 36), (0.06, 0.48, 0.040, 34),
    ]:
        x, y, rad = cx * LW, cy * LH, r * LW
        bd.ellipse((x - rad, y - rad, x + rad, y + rad), fill=(255, 255, 255, a))
    bokeh = bokeh.filter(ImageFilter.GaussianBlur(6))
    rgba = Image.alpha_composite(rgba, bokeh)

    img = rgba.convert("RGB").resize((W, H), Image.LANCZOS)
    return img


def jpeg_bytes(img: Image.Image) -> bytes:
    buf = io.BytesIO()
    img.save(buf, format="JPEG", quality=88, optimize=True, progressive=True, subsampling=0)
    return buf.getvalue()


def main() -> None:
    theme_json = (ROOT / "theme.json").read_bytes()
    wallpaper = jpeg_bytes(build_wallpaper())

    OUT.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(OUT, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
        zf.writestr("theme.json", theme_json)
        zf.writestr("assets/backgrounds/chat_bg.jpg", wallpaper)
    print("built", OUT, OUT.stat().st_size, "bytes (wallpaper", len(wallpaper), "bytes)")

    # 交付副本：zip + 散装热加载目录
    DELIVER.mkdir(parents=True, exist_ok=True)
    shutil.copy2(OUT, DELIVER / "aurora.hctheme.zip")
    loose = DELIVER / "aurora"
    (loose / "assets" / "backgrounds").mkdir(parents=True, exist_ok=True)
    (loose / "theme.json").write_bytes(theme_json)
    (loose / "assets" / "backgrounds" / "chat_bg.jpg").write_bytes(wallpaper)
    print("delivered", DELIVER / "aurora.hctheme.zip", "and", loose)


if __name__ == "__main__":
    main()
