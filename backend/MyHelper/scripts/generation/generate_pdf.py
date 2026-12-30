#!/usr/bin/env python3
"""python3 scripts/generation/generate_pdf.py output.pdf < document.json

输入为 DocumentData（title 和 blocks）。
字体可通过 DOCUMENT_PDF_FONT 指定，或将静态中文 TrueType 字体放到
scripts/generation/fonts/NotoSansSC-Regular.ttf。Linux 也可安装 fonts-wqy-zenhei。
退出码 0 表示成功，3 表示模型数据无效，1 表示本地生成失败。
"""

import argparse
import json
import logging
import os
import re
import sys
from itertools import chain
from pathlib import Path
from tempfile import NamedTemporaryFile
from xml.sax.saxutils import escape

from reportlab.lib import colors
from reportlab.lib.pagesizes import A4, landscape
from reportlab.lib.styles import ParagraphStyle
from reportlab.lib.units import mm
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont, TTFError
from reportlab.platypus import LongTable, PageBreak, Paragraph, SimpleDocTemplate, TableStyle


INVALID_TEXT = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f\ud800-\udfff\ufffe\uffff]")
FONT = "DocumentPDF"
MARGIN = 20 * mm
INK = colors.HexColor("#192E40")
ACCENT = colors.HexColor("#194E6B")


class DocumentError(ValueError):
    """只包含字段位置和规则，避免日志泄露模型返回的正文。"""


def check_text(value, field, allow_empty=False):
    if not isinstance(value, str) or INVALID_TEXT.search(value) or (not allow_empty and not value.strip()):
        raise DocumentError(f"{field} 文本无效")
    return value


def register_font():
    configured = os.environ.get("DOCUMENT_PDF_FONT")
    # 只使用服务端配置或本机字体，绝不读取模型指定的路径。
    candidates = [(Path(configured), 0)] if configured else [
        (Path(__file__).parent / "fonts" / "NotoSansSC-Regular.ttf", 0),
        (Path("/System/Library/Fonts/STHeiti Light.ttc"), 1),  # 简体中文
        (Path("/Library/Fonts/Arial Unicode.ttf"), 0),
        (Path("/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc"), 0),
        (Path("/usr/share/fonts/truetype/arphic/uming.ttc"), 0),
        (Path("C:/Windows/Fonts/msyh.ttc"), 0),
        (Path("C:/Windows/Fonts/simsun.ttc"), 0),
    ]
    for path, index in candidates:
        if not path.is_file():
            continue
        try:
            font = TTFont(FONT, str(path), subfontIndex=index)
        except TTFError:
            continue
        if all(font.face.charToGlyph.get(ord(ch)) for ch in "中文"):
            pdfmetrics.registerFont(font)
            return
    raise FileNotFoundError("缺少可嵌入的中文 TrueType 字体")


def paragraph(text, size=11.5, color=INK, **options):
    style = ParagraphStyle("Document", fontName=FONT, fontSize=size, leading=size * 1.55,
                           wordWrap="CJK", textColor=color, bulletFontName=FONT,
                           bulletFontSize=size, allowWidows=0, allowOrphans=0, **options)
    # ReportLab 支持富文本标签，模型内容必须先转义，原始换行单独处理。
    return Paragraph("<br/>".join(escape(text).splitlines()), style)


def make_table(block, field, width):
    headers, rows = block.get("headers"), block.get("rows")
    if not isinstance(headers, list) or not headers or not isinstance(rows, list):
        raise DocumentError(f"{field} 需要非空 headers 和 rows 数组")
    weights = [1] * len(headers)
    cells = []
    for i, row in enumerate(chain([headers], rows)):
        location = f"{field}.headers" if i == 0 else f"{field}.rows[{i - 1}]"
        if not isinstance(row, list) or len(row) != len(headers):
            raise DocumentError(f"{location} 的列数与表头不一致")
        values = []
        for col, value in enumerate(row):
            check_text(value, f"{location}[{col}]", allow_empty=i > 0)
            length = pdfmetrics.stringWidth(value, FONT, 10)
            weights[col] = max(weights[col], min(160, length + 12))
            values.append(paragraph(value, 10, colors.white if i == 0 else INK))
        cells.append(values)

    # 先为短列保留宽度，再按内容分配剩余空间，避免长文本挤掉其他列。
    minimum = min(58, width / len(headers) * 0.8)
    if minimum < 22:
        raise DocumentError(f"{field} 列数过多，请将表格拆分后重试")
    extra = (width - len(headers) * minimum) / sum(weights)
    table = LongTable(cells, colWidths=[minimum + extra * w for w in weights],
                      repeatRows=1, splitInRow=1, spaceBefore=5, spaceAfter=10)
    table.setStyle(TableStyle([
        ("BACKGROUND", (0, 0), (-1, 0), ACCENT),
        ("ROWBACKGROUNDS", (0, 1), (-1, -1), [colors.white, colors.HexColor("#F2F6F9")]),
        ("GRID", (0, 0), (-1, -1), 0.4, colors.HexColor("#C6D5DF")),
        ("VALIGN", (0, 0), (-1, -1), "TOP"),
        ("TOPPADDING", (0, 0), (-1, -1), 5),
        ("BOTTOMPADDING", (0, 0), (-1, -1), 5),
    ]))
    return table


def make_story(title, blocks, width):
    story = [paragraph(title, 20, spaceAfter=12, keepWithNext=True)]
    for index, block in enumerate(blocks):
        field = f"blocks[{index}]"
        if not isinstance(block, dict):
            raise DocumentError(f"{field} 必须是对象")
        kind = block.get("type")
        if kind == "HEADING":
            level = block.get("level")
            if level is None:
                level = 1
            if type(level) is not int or not 1 <= level <= 3:
                raise DocumentError(f"{field}.level 必须是整数 1、2 或 3")
            text = check_text(block.get("text"), f"{field}.text")
            story.append(paragraph(text, (16, 14, 12)[level - 1], ACCENT, spaceBefore=10,
                                   spaceAfter=6, keepWithNext=True))
        elif kind == "PARAGRAPH":
            text = check_text(block.get("text"), f"{field}.text")
            story.append(paragraph(text, spaceAfter=7))
        elif kind in ("BULLET_LIST", "NUMBERED_LIST"):
            items = block.get("items")
            if not isinstance(items, list) or not items:
                raise DocumentError(f"{field}.items 必须是非空数组")
            numbered = kind == "NUMBERED_LIST"
            indent = 14 + len(str(len(items))) * 8 if numbered else 18
            for i, item in enumerate(items):
                text = check_text(item, f"{field}.items[{i}]")
                p = paragraph(text, leftIndent=indent, spaceAfter=4)
                p.bulletText = f"{i + 1}." if numbered else "•"
                story.append(p)
        elif kind == "TABLE":
            story.append(make_table(block, field, width))
        elif kind == "PAGE_BREAK":
            story.append(PageBreak())
        else:
            raise DocumentError(f"{field}.type 缺失或不支持")
    return story


def draw_footer(canvas, doc):
    canvas.saveState()
    canvas.setFont(FONT, 9)
    canvas.setFillColor(colors.HexColor("#566C7D"))
    canvas.drawCentredString(doc.pagesize[0] / 2, 10 * mm, str(doc.page))
    canvas.restoreState()


def generate_pdf(data, output_path):
    path = Path(output_path)
    if path.suffix.lower() != ".pdf":
        raise DocumentError("输出文件名必须以 .pdf 结尾")
    if not isinstance(data, dict):
        raise DocumentError("文档数据必须是对象")
    title = check_text(data.get("title"), "title")
    blocks = data.get("blocks")
    if not isinstance(blocks, list) or not blocks:
        raise DocumentError("blocks 必须是非空数组")
    if all(isinstance(b, dict) and b.get("type") == "PAGE_BREAK" for b in blocks):
        raise DocumentError("文档不能只有分页符")

    register_font()
    wide = any(isinstance(b, dict) and b.get("type") == "TABLE"
               and isinstance(b.get("headers"), list) and len(b["headers"]) > 7 for b in blocks)
    page_size = landscape(A4) if wide else A4
    # SimpleDocTemplate 的默认框架左右各有 6 pt 内边距。
    story = make_story(title, blocks, page_size[0] - 2 * MARGIN - 12)
    path.parent.mkdir(parents=True, exist_ok=True)
    with NamedTemporaryFile(dir=path.parent, suffix=".pdf", delete=False) as tmp:
        temporary = Path(tmp.name)
    try:
        doc = SimpleDocTemplate(str(temporary), pagesize=page_size, title=title,
                                leftMargin=MARGIN, rightMargin=MARGIN, topMargin=MARGIN,
                                bottomMargin=MARGIN)
        doc.build(story, onFirstPage=draw_footer, onLaterPages=draw_footer)
        temporary.replace(path)
    finally:
        temporary.unlink(missing_ok=True)


def main():
    logging.basicConfig(format="%(levelname)s %(message)s")
    parser = argparse.ArgumentParser(description="读取 DocumentData JSON 并生成 PDF 文档")
    parser.add_argument("output_path", type=Path, help="输出 .pdf 文件路径")
    args = parser.parse_args()
    try:
        generate_pdf(json.load(sys.stdin.buffer), args.output_path)
    except Exception as exc:
        invalid = isinstance(exc, (DocumentError, json.JSONDecodeError, UnicodeDecodeError))
        if isinstance(exc, DocumentError):
            reason = str(exc)
        elif isinstance(exc, FileNotFoundError):
            reason = "请检查 DOCUMENT_PDF_FONT 字体配置和输出目录"
        else:
            reason = "请检查输入 JSON" if invalid else "请检查排版和输出路径"
        logging.error("生成 PDF 失败 file=%r errorType=%s reason=%s",
                      args.output_path.name, type(exc).__name__, reason)
        return 3 if invalid else 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
