# -*- coding: utf-8 -*-
"""
SableOS 标识资产生成器
=====================
从同一条飞鸟剪影生成全套标识，保证各尺寸 / 各变体形状一致。

侧飞的燕：长翅抬起，头与喙朝前，叉尾收在身后。
填充剪影（不是描边），16px 仍能看出翅和尾。
配色沿用燃金渐变 #FADFA6 → #F2B441 → #CE8B12，深色圆角底。
"""
import os

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)))

# 64×64。由手调稿整体下移 3.5、左移 1，使剪影落在画布光学中心附近。
BIRD = (
    "M57.00 36.50"
    "C53.00 32.00 48.00 30.70 44.20 33.70"
    "C43.00 21.50 37.00 11.50 27.00 10.00"
    "C33.00 17.50 37.50 26.50 39.20 34.50"
    "C29.00 33.70 17.00 35.50 7.00 31.00"
    "C15.00 36.50 19.00 37.70 23.50 39.10"
    "C17.00 43.50 11.00 51.00 14.50 53.50"
    "C25.00 49.50 37.00 44.00 44.00 39.70"
    "C48.50 38.10 53.00 37.30 57.00 36.50Z"
)

DESC = "侧飞的燕：长翅抬起，头朝前，叉尾在后。"


def mark(fill="url(#forge)"):
    return '  <path fill="{}" d="{}"/>'.format(fill, BIRD)


FORGE_GRAD = """    <linearGradient id="forge" x1="0.08" y1="0" x2="0.92" y2="1">
      <stop offset="0" stop-color="#FADFA6"/>
      <stop offset="0.42" stop-color="#F2B441"/>
      <stop offset="1" stop-color="#CE8B12"/>
    </linearGradient>"""

TILE_GRAD = """    <linearGradient id="tile" x1="0" y1="0" x2="0.35" y2="1">
      <stop offset="0" stop-color="#1E1915"/>
      <stop offset="1" stop-color="#0D0B0A"/>
    </linearGradient>
    <radialGradient id="glow" cx="0.5" cy="0.42" r="0.48">
      <stop offset="0" stop-color="#F2B441" stop-opacity="0.16"/>
      <stop offset="1" stop-color="#F2B441" stop-opacity="0"/>
    </radialGradient>"""


def write(name, content, folder=OUT):
    path = os.path.join(folder, name)
    with open(path, "w", encoding="utf-8") as f:
        f.write(content)
    print("  {:<34} {:>6} B".format(name, len(content.encode("utf-8"))))


def svg_open(w, h, title, desc):
    return (
        '<svg xmlns="http://www.w3.org/2000/svg" width="{w}" height="{h}" '
        'viewBox="0 0 {w} {h}" role="img" aria-labelledby="t d">\n'
        '  <title id="t">{title}</title>\n'
        '  <desc id="d">{desc}</desc>\n  <defs>\n'
    ).format(w=w, h=h, title=title, desc=desc)


print("生成 SableOS 标识资产\n" + "-" * 56)

svg = svg_open(512, 512, "SableOS", DESC)
svg += TILE_GRAD + "\n" + FORGE_GRAD + "\n  </defs>\n"
svg += '  <rect width="512" height="512" rx="112" fill="url(#tile)"/>\n'
svg += '  <rect x="1" y="1" width="510" height="510" rx="111" fill="none" stroke="#FFFFFF" stroke-opacity="0.07" stroke-width="2"/>\n'
svg += '  <circle cx="256" cy="230" r="180" fill="url(#glow)"/>\n'
svg += '  <g transform="scale(8)">\n' + mark() + "\n  </g>\n</svg>\n"
write("logo.svg", svg)

svg = svg_open(64, 64, "SableOS 标识", DESC)
svg += FORGE_GRAD + "\n  </defs>\n" + mark() + "\n</svg>\n"
write("logo-mark.svg", svg)
write("logo-concepts/logo-mark.svg", svg, OUT)

svg = svg_open(64, 64, "SableOS 标识（单色）", "单色飞鸟，颜色由外层 currentColor 决定。")
svg += "  </defs>\n" + mark("currentColor") + "\n</svg>\n"
write("logo-mark-mono.svg", svg)

svg = svg_open(64, 64, "SableOS", "favicon：与主标识同一只飞鸟，深色圆角底。")
svg += TILE_GRAD + "\n" + FORGE_GRAD + "\n  </defs>\n"
svg += '  <rect width="64" height="64" rx="14" fill="url(#tile)"/>\n'
svg += '  <rect x="0.5" y="0.5" width="63" height="63" rx="13.5" fill="none" stroke="#FFFFFF" stroke-opacity="0.07"/>\n'
svg += '  <circle cx="32" cy="28" r="22" fill="url(#glow)"/>\n'
svg += mark() + "\n</svg>\n"
write("favicon.svg", svg)


def lockup(bg_dark, name):
    fg = "#F6F2ED" if bg_dark else "#131110"
    sub = "#A8A099" if bg_dark else "#5A524B"
    svg = (
        '<svg xmlns="http://www.w3.org/2000/svg" width="640" height="160" '
        'viewBox="0 0 640 160" role="img" aria-labelledby="t d">\n'
        '  <title id="t">SableOS 横向组合标识</title>\n'
        '  <desc id="d">飞鸟与字标水平排列，字标下方为英文定位语。</desc>\n  <defs>\n'
    )
    svg += FORGE_GRAD + "\n  </defs>\n"
    svg += '  <g transform="translate(22 38) scale(1.15)">\n' + mark() + "\n  </g>\n"
    svg += (
        '  <g font-family="Inter, \'HarmonyOS Sans SC\', system-ui, \'Segoe UI\', sans-serif">\n'
        '    <text x="148" y="74" font-size="46" font-weight="600" letter-spacing="-1.6" fill="{}">'
        'SableOS</text>\n'
        '    <text x="150" y="102" font-size="14" letter-spacing="2.4" fill="{}">'
        'AGENT HARNESS OS for JAVA</text>\n'
        "  </g>\n</svg>\n"
    ).format(fg, sub)
    write(name, svg)


lockup(True, "logo-horizontal-dark.svg")
lockup(False, "logo-horizontal-light.svg")

sheet = (
    '<svg xmlns="http://www.w3.org/2000/svg" width="720" height="220" '
    'viewBox="0 0 720 220" role="img" aria-labelledby="t d">\n'
    '  <title id="t">SableOS 飞鸟标识</title>\n'
    '  <desc id="d">同一只侧飞的燕，在 128、64、32 三档尺寸下的样子。</desc>\n  <defs>\n'
    + TILE_GRAD + "\n" + FORGE_GRAD + "\n  </defs>\n"
    '  <rect width="720" height="220" rx="20" fill="#131110"/>\n'
    '  <g transform="translate(36 46) scale(2)">\n' + mark() + "\n  </g>\n"
    '  <g transform="translate(220 78)">\n' + mark() + "\n  </g>\n"
    '  <g transform="translate(340 94) scale(0.5)">\n' + mark() + "\n  </g>\n"
    '  <g font-family="Inter, system-ui, sans-serif" fill="#A8A099" font-size="13">\n'
    '    <text x="36" y="196">128</text>\n'
    '    <text x="220" y="196">64</text>\n'
    '    <text x="340" y="196">32</text>\n'
    "  </g>\n</svg>\n"
)
write("_compare-marks.svg", sheet)

print("-" * 56)
print("飞鸟路径已写入全套标识")
