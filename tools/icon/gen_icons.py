"""InsightLens 图标生成器。

方向：从名字入手 —— InsightLens = 洞察 + 镜头，以字母 I 为骨架，
延伸出"举着望远镜观察"的剪影；配色取橙白（底色 #BC5F2C，图形 #FFFFFF）。

保留第一轮暖墨底方案（A/B/C）的生成逻辑，输出到 out/preview-warm.png。
用法：python tools/icon/gen_icons.py
"""

from pathlib import Path

import math

from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageOps

BASE = 1024          # 逻辑画布边长
S = 3                # 超采样倍数（抗锯齿）
C = BASE * S

# 深墨系列（第一轮）
INK_TOP = (52, 46, 41)
INK_BOTTOM = (30, 26, 23)
INK = (44, 39, 35)
ORANGE = (183, 95, 49)
ORANGE_LT = (212, 120, 63)
ORANGE_DK = (156, 76, 38)
CREAM = (246, 242, 234)

# 橙白系列（当前方向）
O_TOP = (204, 111, 55)
O_BOTTOM = (162, 76, 31)
WHITE = (255, 255, 255)

# 亮橙系列：底色更亮、更饱和，避免偏棕的"生锈"观感
B_TOP = (255, 146, 84)
B_BOTTOM = (228, 88, 34)

OUT = Path(__file__).resolve().parent / "out"
SIZES = [1024, 512, 256, 128, 64, 48, 32, 24, 16]


def k(v):
    return int(round(v * S))


def canvas():
    return Image.new("RGBA", (C, C), (0, 0, 0, 0))


def vertical_mask(size):
    g = Image.new("L", (1, 256))
    for y in range(256):
        g.putpixel((0, y), y)
    return g.resize((size, size), Image.BICUBIC)


def disc(size):
    """真正的圆形径向衰减：中心 255，半径 size/2 处为 0，圆外全 0。

    Image.radial_gradient 到四角才衰减完，半径处仍有 0.707，
    直接当遮罩会在 paste 边界留下可见硬边。
    """
    g = Image.radial_gradient("L").resize((size, size), Image.BICUBIC)
    return g.point(lambda v: max(0, int(255 * (1 - v / 180.0))))


def color_disc(cx, cy, r, c_in, c_out):
    d = int(r * S * 2)
    g = ImageOps.colorize(disc(d), c_in, c_out).convert("RGBA")
    layer = canvas()
    layer.paste(g, (k(cx) - d // 2, k(cy) - d // 2))
    return layer


def plate(top, bottom, radius=230, inset=42, glow=(255, 200, 155), glow_alpha=0.17):
    """圆角底板：竖向渐变 + 右上偏心柔光，裁在圆角内。"""
    mask = Image.new("L", (C, C), 0)
    ImageDraw.Draw(mask).rounded_rectangle(
        (k(inset), k(inset), k(BASE - inset), k(BASE - inset)), radius=k(radius), fill=255
    )
    grad = ImageOps.colorize(vertical_mask(C), top, bottom).convert("RGBA")

    gr = int(C * 0.30)
    gcx, gcy = int(C * 0.68), int(C * 0.32)
    glow_mask = Image.new("L", (C, C), 0)
    glow_mask.paste(disc(gr * 2).point(lambda v: int(v * glow_alpha)), (gcx - gr, gcy - gr))
    glow_layer = Image.new("RGBA", (C, C), glow + (255,))
    glow_layer.putalpha(glow_mask)

    base = Image.alpha_composite(grad, glow_layer)
    out = canvas()
    out.paste(base, (0, 0), mask)
    return out


def halo(img, draw_fn, blur=26, alpha=150):
    layer = canvas()
    draw_fn(ImageDraw.Draw(layer), alpha)
    layer = layer.filter(ImageFilter.GaussianBlur(k(blur)))
    return Image.alpha_composite(img, layer)


def bars(d, x0, base_y, w, gap, heights, radius, fill):
    x = x0
    for h in heights:
        d.rounded_rectangle((k(x), k(base_y - h), k(x + w), k(base_y)), radius=k(radius), fill=fill)
        x += w + gap


def rrect(d, box, radius, fill):
    """逻辑坐标圆角矩形；所有坐标内部统一换算，避免漏乘 S。"""
    d.rounded_rectangle(tuple(k(v) for v in box), radius=k(radius), fill=fill)


def ring(d, box, width, color):
    """逻辑坐标圆环。"""
    d.ellipse(tuple(k(v) for v in box), outline=color, width=k(width))


def round_line(d, pts, width, fill):
    d.line([(k(x), k(y)) for x, y in pts], fill=fill, width=k(width), joint="curve")
    r = width / 2
    for x, y in (pts[0], pts[-1]):
        d.ellipse((k(x - r), k(y - r), k(x + r), k(y + r)), fill=fill)


# ---------------- 橙白方向 ----------------

def arm_and_scope(d, shoulder, elbow, tube_end, tube_w, fill):
    """肩 → 臂 → 镜筒：三段圆角粗线，粗细递增模拟透视。"""
    round_line(d, [shoulder, elbow], 76, fill)
    round_line(d, [elbow, tube_end], tube_w, fill)


def finger_slots(d, p0, p1, count, depth, width, fill):
    """在筒身上开橙色指缝，暗示握住镜筒的手。

    小尺寸下这些缝会自然糊进白色筒身，不影响轮廓。
    """
    dx, dy = p1[0] - p0[0], p1[1] - p0[1]
    L = (dx * dx + dy * dy) ** 0.5
    ux, uy = dx / L, dy / L
    px, py = -uy, ux  # 垂直方向
    for i in range(count):
        t = (i + 1) / (count + 1)
        cx, cy = p0[0] + dx * t, p0[1] + dy * t
        d.line(
            [(k(cx - px * depth), k(cy - py * depth)), (k(cx + px * depth), k(cy + py * depth))],
            fill=fill,
            width=k(width),
        )


def circle(d, cx, cy, r, fill):
    d.ellipse((k(cx - r), k(cy - r), k(cx + r), k(cy + r)), fill=fill)


def inner_highlight(img, radius, inset=42, width=7, alpha=0.20):
    """圆角板内侧上缘的一道亮线，模拟亚克力的边缘反光。"""
    outer = Image.new("L", (C, C), 0)
    ImageDraw.Draw(outer).rounded_rectangle(
        (k(inset), k(inset), k(BASE - inset), k(BASE - inset)), radius=k(radius), fill=255
    )
    inner = Image.new("L", (C, C), 0)
    ImageDraw.Draw(inner).rounded_rectangle(
        (k(inset + width), k(inset + width), k(BASE - inset - width), k(BASE - inset - width)),
        radius=k(max(radius - width, 8)),
        fill=255,
    )
    edge = ImageChops.subtract(outer, inner)
    edge = ImageChops.multiply(edge, vertical_mask(C).point(lambda v: max(0, 235 - int(v * 2.6))))
    layer = Image.new("RGBA", (C, C), (255, 255, 255, 255))
    layer.putalpha(edge.point(lambda v: int(v * alpha)))
    return Image.alpha_composite(img, layer)


def render(shapes_fn, top=B_TOP, bottom=B_BOTTOM, glow_alpha=0.18, shadow=0.20, radius=252):
    """底板 + 图形分层合成，给白色图形加投影，让它从底色上浮起来。"""
    img = plate(top, bottom, glow=(255, 255, 255), glow_alpha=glow_alpha, radius=radius)
    img = inner_highlight(img, radius, alpha=0.14)

    layer = canvas()
    shapes_fn(ImageDraw.Draw(layer))

    if shadow:
        a = layer.split()[3].filter(ImageFilter.GaussianBlur(k(18)))
        a = a.point(lambda v: int(v * shadow))
        sl = Image.new("RGBA", (C, C), (104, 38, 8, 255))
        sl.putalpha(a)
        img = Image.alpha_composite(img, ImageChops.offset(sl, 0, k(8)))

    return Image.alpha_composite(img, layer)


def shapes_r(d):
    """镜头环 + 递增柱：透过镜头看数据增长。"""
    ring(d, (172, 172, 852, 852), 62, WHITE)
    bars(d, 345, 726, 78, 50, [240, 310, 380], 16, WHITE)


def shapes_s(d):
    """同心环 + 中心点：聚焦、洞察、涟漪；符号不落俗套。"""
    ring(d, (172, 172, 852, 852), 34, (255, 255, 255, 130))
    ring(d, (260, 260, 764, 764), 44, (255, 255, 255, 195))
    ring(d, (348, 348, 676, 676), 54, WHITE)
    circle(d, 512, 512, 58, WHITE)


def scheme_r():
    return render(shapes_r)


def scheme_s():
    return render(shapes_s)


def tapered(d, p0, p1, w0, w1, fill):
    """锥形筒：两端宽度不同，末端比环内孔略窄，让镜环像"套在筒口上"。"""
    dx, dy = p1[0] - p0[0], p1[1] - p0[1]
    L = math.hypot(dx, dy)
    nx, ny = -dy / L, dx / L
    pts = [
        (p0[0] + nx * w0 / 2, p0[1] + ny * w0 / 2),
        (p1[0] + nx * w1 / 2, p1[1] + ny * w1 / 2),
        (p1[0] - nx * w1 / 2, p1[1] - ny * w1 / 2),
        (p0[0] - nx * w0 / 2, p0[1] - ny * w0 / 2),
    ]
    d.polygon([(k(x), k(y)) for x, y in pts], fill=fill)


def scheme_q():
    """Q：放大镜 + 递增柱的橙白版 —— 手柄提供独特轮廓，32px 仍可辨。"""
    img = plate(O_TOP, O_BOTTOM, glow=(255, 236, 214), glow_alpha=0.16)
    d = ImageDraw.Draw(img)

    ring(d, (216, 208, 716, 708), 60, WHITE)
    round_line(d, [(643, 635), (790, 782)], 96, WHITE)
    bars(d, 374, 608, 50, 34, [90, 140, 190], 13, WHITE)
    return img


def scheme_o():
    """O：环 + 递增柱（第一轮 A 的橙白版）—— 语义最稳：透过镜头看数据增长。"""
    img = plate(O_TOP, O_BOTTOM, glow=(255, 236, 214), glow_alpha=0.16)
    d = ImageDraw.Draw(img)

    ring(d, (198, 198, 826, 826), 58, WHITE)
    bars(d, 363, 716, 70, 44, [240, 310, 380], 16, WHITE)
    return img


def scheme_p():
    """P：镜头里的 i（点 + 竖），i 最完整，但环内元素偏多。"""
    img = plate(O_TOP, O_BOTTOM, glow=(255, 236, 214), glow_alpha=0.16)
    d = ImageDraw.Draw(img)

    ring(d, (198, 198, 826, 826), 58, WHITE)
    circle(d, 512, 372, 46, WHITE)
    rrect(d, (472, 468, 552, 676), 26, WHITE)
    return img


def shapes_u(d):
    """白底版：同样的环 + 柱，白色填充，颜色在合成阶段用渐变替换。"""
    ring(d, (172, 172, 852, 852), 62, WHITE)
    bars(d, 345, 726, 78, 50, [240, 310, 380], 16, WHITE)


def scheme_u():
    """白底橙图：与界面同源（米白底 + 赤陶橙），质感最干净。

    底板压到暖米色而非纯白，浅色任务栏上仍能看出边界；
    图形用竖向渐变而非平色，避免"贴纸感"。
    """
    img = plate((255, 251, 244), (240, 230, 216), glow=(255, 208, 162), glow_alpha=0.30, radius=252)

    shapes = canvas()
    shapes_u(ImageDraw.Draw(shapes))
    mask = shapes.split()[3]

    grad = ImageOps.colorize(vertical_mask(C), (248, 126, 66), (208, 66, 18)).convert("RGBA")
    grad.putalpha(mask)

    shadow = mask.filter(ImageFilter.GaussianBlur(k(18))).point(lambda v: int(v * 0.18))
    sl = Image.new("RGBA", (C, C), (146, 56, 16, 255))
    sl.putalpha(shadow)
    img = Image.alpha_composite(img, ImageChops.offset(sl, 0, k(8)))
    return Image.alpha_composite(img, grad)


def bubble_mask(d):
    """对话气泡：圆角方主体 + 左下尾巴。

    尾巴根部必须落在主体底边的直线段上（x 介于 196+104 与 828-104 之间），
    否则会跨在圆角上露出一条缝。
    """
    rrect(d, (196, 214, 828, 740), 104, WHITE)
    d.polygon([(k(330), k(700)), (k(280), k(796)), (k(452), k(700))], fill=WHITE)
    circle(d, 280, 796, 22, WHITE)


def negative_layer(shape_fn, holes_fn=None):
    """shape 为白，holes 处镂空（露出底板色）。"""
    shape = canvas()
    shape_fn(ImageDraw.Draw(shape))
    alpha = shape.split()[3]
    if holes_fn:
        holes = canvas()
        holes_fn(ImageDraw.Draw(holes))
        alpha = ImageChops.subtract(alpha, holes.split()[3])
    layer = Image.new("RGBA", (C, C), WHITE)
    layer.putalpha(alpha)
    return layer


def drop(img, layer, offset=10, blur=20, alpha=0.30):
    a = layer.split()[3].filter(ImageFilter.GaussianBlur(k(blur))).point(lambda v: int(v * alpha))
    sl = Image.new("RGBA", (C, C), (100, 36, 6, 255))
    sl.putalpha(a)
    return Image.alpha_composite(img, ImageChops.offset(sl, 0, k(offset)))


def scheme_v():
    """V：白色对话气泡，气泡内镂空出递增柱 —— 用对话问数据。"""
    img = plate(B_TOP, B_BOTTOM, glow=(255, 255, 255), glow_alpha=0.18, radius=252)
    layer = negative_layer(
        bubble_mask,
        lambda d: bars(d, 328, 667, 84, 58, [240, 310, 380], 18, WHITE),
    )
    img = drop(img, layer, 10, 22, 0.30)
    return Image.alpha_composite(img, layer)


def scheme_w():
    """W：同样的气泡，内部镂空出上升趋势线。"""
    img = plate(B_TOP, B_BOTTOM, glow=(255, 255, 255), glow_alpha=0.18, radius=252)

    def holes(d):
        round_line(d, [(330, 600), (432, 488), (534, 542), (700, 392)], 46, WHITE)
        circle(d, 700, 392, 44, WHITE)

    layer = negative_layer(bubble_mask, holes)
    img = drop(img, layer, 10, 22, 0.30)
    return Image.alpha_composite(img, layer)


def round_bubble_mask(d):
    """圆形气泡：圆 = 镜头，左下尾巴 = 对话。"""
    circle(d, 512, 468, 332, WHITE)
    d.polygon([(k(340), k(742)), (k(280), k(828)), (k(492), k(730))], fill=WHITE)
    circle(d, 280, 828, 22, WHITE)


def scheme_x():
    """X：圆形对话气泡，内部镂空递增柱。"""
    img = plate(B_TOP, B_BOTTOM, glow=(255, 255, 255), glow_alpha=0.18, radius=252)
    layer = negative_layer(
        round_bubble_mask,
        lambda d: bars(d, 338, 670, 80, 54, [200, 270, 340], 18, WHITE),
    )
    img = drop(img, layer, 10, 22, 0.30)
    return Image.alpha_composite(img, layer)


SCHEMES = [
    ("V", "方气泡 + 数据柱", "用对话问数据；圆角方气泡 + 镂空柱，32px 可辨", scheme_v),
    ("X", "圆气泡 + 数据柱", "圆既是镜头、尾巴又是对话，名字与功能同一个形", scheme_x),
    ("W", "方气泡 + 趋势线", "线稿感，内部是上升趋势，128px 以上更好看", scheme_w),
]


# ---------------- 深墨方向（第一轮，保留） ----------------

def scheme_a():
    img = plate(INK_TOP, INK_BOTTOM)
    cx, cy, r = 512, 512, 310

    def ring(d, a=255):
        d.ellipse((k(cx - r), k(cy - r), k(cx + r), k(cy + r)), outline=ORANGE + (a,), width=k(50))

    img = halo(img, ring, blur=26, alpha=115)
    d = ImageDraw.Draw(img)
    ring(d)
    bars(d, 352, 724, 72, 52, [142, 228, 314], 18, CREAM)
    return img


def scheme_b():
    img = plate((58, 50, 44), (28, 24, 21))
    cx, cy, r = 512, 500, 300
    lens_mask = Image.new("L", (C, C), 0)
    ImageDraw.Draw(lens_mask).ellipse((k(cx - r), k(cy - r), k(cx + r), k(cy + r)), fill=255)
    img.paste(color_disc(cx, cy, r, ORANGE_LT, ORANGE_DK), (0, 0), lens_mask)
    img = halo(
        img,
        lambda d, a=255: d.ellipse((k(cx - r), k(cy - r), k(cx + r), k(cy + r)), fill=ORANGE + (a,)),
        blur=32,
        alpha=95,
    )
    d = ImageDraw.Draw(img)
    d.arc((k(cx - 212), k(cy - 212), k(cx + 212), k(cy + 212)), 192, 252, fill=CREAM + (205,), width=k(46))
    bars(d, 367, 690, 66, 46, [124, 198, 268], 14, CREAM)
    return img


def scheme_c():
    img = plate(INK_TOP, INK_BOTTOM)
    cx, cy, r = 462, 458, 250

    def mag(d, a=255):
        d.ellipse((k(cx - r), k(cy - r), k(cx + r), k(cy + r)), outline=ORANGE + (a,), width=k(60))
        round_line(d, [(646, 642), (796, 792)], 96, ORANGE + (a,))

    img = halo(img, mag, blur=28, alpha=110)
    d = ImageDraw.Draw(img)
    mag(d)
    bars(d, 343, 640, 54, 38, [102, 162, 222], 13, CREAM)
    return img


WARM = [
    ("A", "空心镜头环", "线条轻，任务栏里最耐看", scheme_a),
    ("B", "实心透镜", "亮色块，小尺寸最显眼", scheme_b),
    ("C", "放大镜", "符号最直白", scheme_c),
]


# ---------------- 输出 ----------------

def downsample(master, size):
    return master.resize((size, size), Image.LANCZOS)


def build_preview(masters, schemes, title_note):
    pad, col_w, height = 48, 396, 686
    width = pad * 2 + col_w * len(schemes)
    card = Image.new("RGB", (width, height), (247, 244, 239))
    d = ImageDraw.Draw(card)

    try:
        from PIL import ImageFont

        f_title = ImageFont.truetype("C:/Windows/Fonts/msyhbd.ttc", 26)
        f_body = ImageFont.truetype("C:/Windows/Fonts/msyh.ttc", 17)
        f_small = ImageFont.truetype("C:/Windows/Fonts/msyh.ttc", 15)
    except OSError:
        f_title = f_body = f_small = None

    for i, (key, title, note, _) in enumerate(schemes):
        x = pad + i * col_w
        big = downsample(masters[key], 256)
        card.paste(big, (x + 64, 66), big)
        d.text((x + 64, 22), f"{key}   {title}", fill=(44, 39, 35), font=f_title)
        d.text((x + 64, 336), note, fill=(112, 102, 94), font=f_small)

        sx = x + 64
        for size in (64, 32, 16):
            small = downsample(masters[key], size)
            card.paste(small, (sx, 396), small)
            d.text((sx, 466), f"{size}px", fill=(142, 132, 122), font=f_small)
            if size == 16:
                card.paste(small.resize((64, 64), Image.NEAREST), (sx + 78, 396))
                d.text((sx + 78, 466), "×4", fill=(142, 132, 122), font=f_small)
            sx += 96

    d.text((pad, height - 54), title_note, fill=(152, 142, 132), font=f_body)
    return card


def emit(prefix, fn, sizes=SIZES):
    master = fn().resize((BASE, BASE), Image.LANCZOS)
    for size in sizes:
        downsample(master, size).save(OUT / f"{prefix}-{size}.png")
    return master


def main():
    OUT.mkdir(parents=True, exist_ok=True)

    masters = {key: emit(key, fn) for key, _, _, fn in SCHEMES}
    build_preview(
        masters, SCHEMES, "橙白方向：下排为 Windows 任务栏实际像素，16px 用于判断识别度"
    ).save(OUT / "preview.png")
    print("[ok] 橙白方向 D/E/F -> out/preview.png")

    warm = {key: emit(key, fn) for key, _, _, fn in WARM}
    build_preview(warm, WARM, "深墨暖色方向（第一轮）：与界面同源，供对照").save(OUT / "preview-warm.png")
    print("[ok] 深墨方向 A/B/C -> out/preview-warm.png")


if __name__ == "__main__":
    main()
