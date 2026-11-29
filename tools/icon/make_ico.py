"""把选定方案导出为 Windows 图标资源。

输出：
  frontend/assets/icon.ico      electron-builder 读取，写进 exe 与安装包
  frontend/assets/icon.png      512 母版
  frontend/electron/icon.png   开发模式下 BrowserWindow 的窗口图标
  frontend/public/favicon.png  页面标题栏

ICO 用多尺寸 PNG 编码（Vista+ 原生支持），
每个尺寸都由 1024 母版 LANCZOS 独立缩放，避免 Pillow 内部二次缩放糊边。
"""

import io
import struct
import sys
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
OUT = Path(__file__).resolve().parent / "out"
SIZES = [16, 24, 32, 48, 64, 128, 256]


def write_png_ico(master, path, sizes=SIZES):
    blobs = []
    for s in sizes:
        buf = io.BytesIO()
        master.resize((s, s), Image.LANCZOS).save(buf, format="PNG", optimize=True)
        blobs.append(buf.getvalue())

    header = struct.pack("<HHH", 0, 1, len(sizes))
    offset = 6 + 16 * len(sizes)
    entries = b""
    for s, blob in zip(sizes, blobs):
        dim = 0 if s >= 256 else s          # 256 在 ICONDIRENTRY 里记作 0
        entries += struct.pack("<BBBBHHII", dim, dim, 0, 0, 1, 32, len(blob), offset)
        offset += len(blob)

    path.write_bytes(header + entries + b"".join(blobs))
    return path.stat().st_size


def main(scheme="X"):
    src = OUT / f"{scheme}-1024.png"
    if not src.exists():
        sys.exit(f"缺少源文件 {src}，先运行 gen_icons.py")

    master = Image.open(src).convert("RGBA")

    build = ROOT / "frontend" / "assets"
    build.mkdir(parents=True, exist_ok=True)
    (ROOT / "frontend" / "public").mkdir(parents=True, exist_ok=True)

    size = write_png_ico(master, build / "icon.ico")
    master.resize((512, 512), Image.LANCZOS).save(build / "icon.png")
    master.resize((256, 256), Image.LANCZOS).save(ROOT / "frontend" / "electron" / "icon.png")
    master.resize((64, 64), Image.LANCZOS).save(ROOT / "frontend" / "public" / "favicon.png")

    print(f"[ok] icon.ico  {size / 1024:.0f} KB  ({len(SIZES)} 个尺寸: {SIZES})")
    print(f"[ok] icon.png / electron/icon.png / public/favicon.png")


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "X")
