"""生成 VisionGlass 主题包（.hctheme.zip）。

用法：python build_visionglass.py
输出：app/src/main/assets/themes/visionglass.hctheme.zip

依赖 Pillow（仅构建期用，运行时不需要）。
"""
import io
import os
import zipfile
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter

ROOT = Path(__file__).resolve().parent
REPO = ROOT.parent.parent
OUT = REPO / "app" / "src" / "main" / "assets" / "themes" / "visionglass.hctheme.zip"

# ---- Figma 取色 ----
GREEN = (25, 185, 77)
WHITE = (255, 255, 255)
DARK_BG_TOP = (138, 138, 145)
DARK_BG_MID = (108, 108, 116)
DARK_BG_BOTTOM = (86, 86, 94)
ICON_DARK = (28, 28, 30)

# 气泡九宫格几何（@3x：1dp = 3px）
BUBBLE = 120
RADIUS = 36
PAD_H = 36
PAD_V = 24


def rounded_gradient(size: int, radius: int, top_rgba, bottom_rgba, stroke_rgba=None, stroke_w: int = 0) -> Image.Image:
    """4x 超采样画圆角矩形 + 竖直渐变 + 可选描边，再缩回目标尺寸。"""
    ss = 4
    big = size * ss
    r = radius * ss
    mask = Image.new("L", (big, big), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, big - 1, big - 1), radius=r, fill=255)
    grad = Image.new("RGBA", (big, big), (0, 0, 0, 0))
    gp = grad.load()
    for y in range(big):
        t = y / max(1, big - 1)
        c = tuple(int(round(top_rgba[i] * (1 - t) + bottom_rgba[i] * t)) for i in range(4))
        for x in range(big):
            gp[x, y] = c
    grad.putalpha(mask)
    if stroke_rgba and stroke_w > 0:
        overlay = Image.new("RGBA", (big, big), (0, 0, 0, 0))
        od = ImageDraw.Draw(overlay)
        od.rounded_rectangle(
            (0, 0, big - 1, big - 1), radius=r, outline=stroke_rgba, width=stroke_w * ss
        )
        grad = Image.alpha_composite(grad, overlay)
    return grad.resize((size, size), Image.LANCZOS)


def nine_patch(inner: Image.Image) -> Image.Image:
    """把内图包成一圈 1px 九宫格标记边（MessageBubbleStore 支持 raw border 格式）。"""
    w, h = inner.size
    full = Image.new("RGBA", (w + 2, h + 2), (0, 0, 0, 0))
    full.paste(inner, (1, 1))
    px = full.load()
    black = (0, 0, 0, 255)

    def mark_row(y, a, b):
        for x in range(a, b + 1):
            px[x, y] = black

    def mark_col(x, a, b):
        for y in range(a, b + 1):
            px[x, y] = black

    # 拉伸区：inner [RADIUS, size-RADIUS]
    sx0, sx1 = RADIUS, w - RADIUS
    sy0, sy1 = RADIUS, h - RADIUS
    # 内容 padding：左右 PAD_H，上下 PAD_V
    cx0, cx1 = PAD_H, w - PAD_H
    cy0, cy1 = PAD_V, h - PAD_V
    mark_row(0, sx0 + 1, sx1)          # top -> xDivs
    mark_col(0, sy0 + 1, sy1)          # left -> yDivs
    mark_row(h + 1, cx0 + 1, cx1)      # bottom -> contentX
    mark_col(w + 1, cy0 + 1, cy1)      # right -> contentY
    return full


def make_bubbles() -> dict:
    out = {}
    left = nine_patch(rounded_gradient(
        BUBBLE, RADIUS,
        (255, 255, 255, 46), (255, 255, 255, 28),
        stroke_rgba=(255, 255, 255, 64), stroke_w=2,
    ))
    right = nine_patch(rounded_gradient(
        BUBBLE, RADIUS,
        (34, 197, 90, 255), (22, 174, 72, 255),
        stroke_rgba=(255, 255, 255, 24), stroke_w=2,
    ))
    system = nine_patch(rounded_gradient(
        BUBBLE, RADIUS,
        (0, 0, 0, 78), (0, 0, 0, 59),
    ))
    for name in ("left_light", "left_dark", "red_packet_left_light", "red_packet_left_dark",
                 "transfer_left_light", "transfer_left_dark"):
        out[f"bubbles/{name}.png"] = left
    for name in ("right_light", "right_dark", "red_packet_right_light", "red_packet_right_dark",
                 "transfer_right_light", "transfer_right_dark"):
        out[f"bubbles/{name}.png"] = right
    out["bubbles/system_light.png"] = system
    out["bubbles/system_dark.png"] = system
    return out


def make_background() -> Image.Image:
    """暖灰室内虚化壁纸（复刻 Figma 稿里的虚化房间背景，浅色版）：中亮度，暗色文字可读。"""
    w, h = 1080, 2340
    img = Image.new("RGB", (w, h))
    px = img.load()
    top = (172, 165, 157)
    mid = (150, 144, 137)
    bot = (117, 111, 105)
    for y in range(h):
        t = y / (h - 1)
        if t < 0.5:
            k = t / 0.5
            c = tuple(int(top[i] * (1 - k) + mid[i] * k) for i in range(3))
        else:
            k = (t - 0.5) / 0.5
            c = tuple(int(mid[i] * (1 - k) + bot[i] * k) for i in range(3))
        for x in range(w):
            px[x, y] = c

    layer = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    d.rounded_rectangle((-140, 120, 520, 1020), radius=70, fill=(214, 207, 196, 160))   # 左侧亮窗
    d.rounded_rectangle((780, -140, 1200, 840), radius=50, fill=(92, 84, 77, 170))     # 右上深色柜体
    d.rounded_rectangle((430, 600, 700, 1460), radius=40, fill=(174, 160, 143, 130))   # 中部暖色墙板
    d.ellipse((630, 740, 1000, 1110), fill=(255, 226, 188, 140))                       # 台灯暖光
    d.rounded_rectangle((-100, 1600, 1180, 2440), radius=0, fill=(86, 80, 74, 155))    # 桌面暗带
    d.rounded_rectangle((800, 1540, 1140, 2080), radius=44, fill=(68, 62, 58, 150))    # 右下深色摆件
    d.rounded_rectangle((60, 1260, 340, 1680), radius=40, fill=(196, 186, 170, 110))   # 中左浅色靠垫
    layer = layer.filter(ImageFilter.GaussianBlur(120))
    img = Image.alpha_composite(img.convert("RGBA"), layer)

    vignette = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    vp = vignette.load()
    for y in range(h):
        for x in range(w):
            dx = (x - w / 2) / (w / 2)
            dy = (y - h / 2) / (h / 2)
            dd = min(1.0, (dx * dx + dy * dy) ** 0.5 / 1.4)
            vp[x, y] = (0, 0, 0, int(60 * dd * dd))
    img = Image.alpha_composite(img, vignette)
    return img.convert("RGB")


def recolor_icon(src: Path, rgb) -> Image.Image:
    im = Image.open(src).convert("RGBA")
    px = im.load()
    for y in range(im.height):
        for x in range(im.width):
            r, g, b, a = px[x, y]
            if a > 0:
                px[x, y] = (rgb[0], rgb[1], rgb[2], a)
    return im


def make_icons() -> dict:
    src = ROOT / "icons_src"
    mapping = {
        "wechat": "tab_msg_on.png",
        "contacts": "tab_contacts_on.png",
        "discover": "tab_moments_on.png",
        "me": "tab_fav_on.png",
    }
    out = {}
    for key, fname in mapping.items():
        out[f"icons/tab_{key}.png"] = recolor_icon(src / fname, ICON_DARK)
    return out


def png_bytes(img: Image.Image) -> bytes:
    buf = io.BytesIO()
    img.save(buf, format="PNG", optimize=True)
    return buf.getvalue()


KOTLIN_OUT = (
    REPO
    / "app"
    / "src"
    / "main"
    / "java"
    / "com"
    / "yutheme"
    / "theme"
    / "VisionGlassBuiltin.kt"
)


def write_builtin_kotlin() -> None:
    """把 zip 字节以 base64 写进 Kotlin 常量，作为内置包兜底来源。

    微信进程里模块 APK 可能被隐藏应用策略屏蔽而读不到 assets，
    这份常量不依赖任何文件路径，永远可读。每段 4000 字符，避开常量池 64KB 上限。
    """
    import base64

    raw = OUT.read_bytes()
    b64 = base64.b64encode(raw).decode("ascii")
    chunks = [b64[i : i + 4000] for i in range(0, len(b64), 4000)]
    lines = [
        "package com.yutheme.theme",
        "",
        "/**",
        " * VisionGlass 内置主题包兜底副本（由 design/visionglass/build_visionglass.py 生成，勿手改）。",
        " * 模块 APK 被隐藏应用策略屏蔽、取不到 assets 时，直接从字节解码内置 zip。",
        " */",
        "internal object VisionGlassBuiltin {",
        '    const val FILE_NAME = "visionglass.hctheme.zip"',
        "    private val CHUNKS = arrayOf(",
    ]
    lines += [f'        "{c}",' for c in chunks]
    lines += [
        "    )",
        "    fun zipBytes(): ByteArray =",
        '        android.util.Base64.decode(CHUNKS.joinToString(""), android.util.Base64.NO_WRAP)',
        "}",
        "",
    ]
    KOTLIN_OUT.write_text("\n".join(lines), encoding="utf-8")
    print("wrote", KOTLIN_OUT, len(b64), "base64 chars")


def main() -> None:
    theme_json = (ROOT / "theme.json").read_bytes()
    files = {}
    files.update(make_bubbles())
    for key in ("wechat", "contacts", "discover", "me"):
        pass
    files.update(make_icons())

    OUT.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(OUT, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
        zf.writestr("theme.json", theme_json)
        for rel, img in sorted(files.items()):
            zf.writestr(f"assets/{rel}", png_bytes(img))
        buf = io.BytesIO()
        make_background().save(buf, format="JPEG", quality=86, optimize=True)
        zf.writestr("assets/backgrounds/chat_bg.jpg", buf.getvalue())

    # 清理旧的内置 Cover 包（新项目只保留 VisionGlass）
    for old in OUT.parent.glob("Cover-*.json"):
        old.unlink()

    write_builtin_kotlin()

    print("built", OUT, OUT.stat().st_size, "bytes")
    with zipfile.ZipFile(OUT) as zf:
        for i in zf.infolist():
            print(" ", i.filename, i.file_size)


if __name__ == "__main__":
    main()
