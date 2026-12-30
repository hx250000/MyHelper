#!/usr/bin/env python3
"""python3 scripts/generation/generate_word.py output.docx < document.json

从标准输入读取 UTF-8 的 DocumentData（title 和 blocks）。
输出路径只使用命令行参数，不使用模型返回的 fileName。
"""

import argparse
import json
import logging
import re
import sys
from itertools import chain
from pathlib import Path
from tempfile import NamedTemporaryFile
from unicodedata import east_asian_width

from docx import Document
from docx.oxml import OxmlElement
from docx.oxml.ns import qn
from docx.shared import Emu, Inches, Pt, RGBColor


INVALID_TEXT = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f\ud800-\udfff\ufffe\uffff]")


class DocumentError(ValueError):
    """仅包含字段位置和校验规则，不记录用户正文。"""


def check_text(value, field, allow_empty=False):
    if not isinstance(value, str) or INVALID_TEXT.search(value) or (not allow_empty and not value.strip()):
        raise DocumentError(f"{field} 需要有效文本" if allow_empty else f"{field} 需要非空有效文本")
    return value


def configure_styles(doc):
    section = doc.sections[0]
    section.page_width, section.page_height = Inches(8.5), Inches(11)
    section.left_margin = section.right_margin = Inches(1)
    section.top_margin = section.bottom_margin = Inches(1)
    sizes = {"Normal": 12, "Title": 18, "Heading 1": 15, "Heading 2": 13, "Heading 3": 12,
             "List Number": 12, "List Bullet": 12}
    for name, size in sizes.items():
        style = doc.styles[name]
        heading = name == "Title" or name.startswith("Heading")
        style.font.name = "Times New Roman"
        style.font.size = Pt(size)
        style.font.bold = heading
        style.font.color.rgb = RGBColor.from_string("000000")
        fonts = style.element.rPr.rFonts
        for key in ("asciiTheme", "hAnsiTheme", "eastAsiaTheme"):
            fonts.attrib.pop(qn("w:" + key), None)
        fonts.set(qn("w:eastAsia"), "黑体" if heading else "宋体")
        fmt = style.paragraph_format
        fmt.space_before = Pt(10 if name.startswith("Heading") else 0)
        fmt.space_after = Pt(6)
        fmt.line_spacing = 1.1 if heading else 1.25
        fmt.keep_with_next = heading
        fmt.widow_control = True
    for border in doc.styles["Title"].element.xpath("./w:pPr/w:pBdr/w:bottom"):
        border.set(qn("w:val"), "nil")


def write_list(doc, block, field):
    items = block.get("items")
    if not isinstance(items, list) or not items:
        raise DocumentError(f"{field}.items 必须是非空数组")
    style = "List Number" if block["type"] == "NUMBERED_LIST" else "List Bullet"
    # 沿用 Word 模板的原生列表样式，给每个内容块分配独立编号，避免跨列表续号。
    numbering = doc.part.numbering_part.element
    base_id = doc.styles[style].element.pPr.numPr.numId.val
    definition = numbering.num_having_numId(base_id).abstractNumId.val
    num = numbering.add_num(definition)
    num.add_lvlOverride(ilvl=0).add_startOverride(1)
    for i, item in enumerate(items):
        paragraph = doc.add_paragraph(check_text(item, f"{field}.items[{i}]"), style)
        props = paragraph._p.get_or_add_pPr().get_or_add_numPr()
        props.get_or_add_ilvl().val = 0
        props.get_or_add_numId().val = num.numId


def write_table(doc, block, field):
    headers, rows = block.get("headers"), block.get("rows")
    if not isinstance(headers, list) or not 1 <= len(headers) <= 63:
        raise DocumentError(f"{field}.headers 必须包含 1 到 63 列")
    if not isinstance(rows, list):
        raise DocumentError(f"{field}.rows 必须是数组")

    # 按中英文文本宽度分配列宽，为短列保留空间，同时限制超长文字的影响。
    weights = [16] * len(headers)
    for i, values in enumerate(chain([headers], rows)):
        location = f"{field}.headers" if i == 0 else f"{field}.rows[{i - 1}]"
        if not isinstance(values, list) or len(values) != len(headers):
            raise DocumentError(f"{location} 的列数与表头不一致")
        for col, value in enumerate(values):
            check_text(value, f"{location}[{col}]", allow_empty=i > 0)
            width = sum(2 if east_asian_width(ch) in "WF" else 1 for ch in value)
            weights[col] = max(weights[col], min(32, width + 2))

    section = doc.sections[0]
    available = section.page_width - section.left_margin - section.right_margin
    table = doc.add_table(rows=0, cols=len(headers))
    table.autofit = False
    table.style = "Table Grid"
    total = sum(weights)
    for column, weight in zip(table.columns, weights):
        column.width = Emu(round(available * weight / total))
    borders = OxmlElement("w:tblBorders")
    for edge in ("top", "left", "bottom", "right", "insideH", "insideV"):
        border = OxmlElement("w:" + edge)
        border.set(qn("w:val"), "single")
        border.set(qn("w:sz"), "4")
        border.set(qn("w:color"), "D9D9D9")
        borders.append(border)
    table._tbl.tblPr.insert_element_before(borders, "w:tblLayout", "w:tblLook")
    for i, values in enumerate(chain([headers], rows)):
        row = table.add_row()
        if i == 0:
            row._tr.get_or_add_trPr().append(OxmlElement("w:tblHeader"))
        for cell, value in zip(row.cells, values):
            paragraph = cell.paragraphs[0]
            paragraph.paragraph_format.space_before = Pt(4)
            paragraph.paragraph_format.space_after = Pt(4)
            paragraph.paragraph_format.keep_with_next = i == 0 and bool(rows)
            run = paragraph.add_run(value)
            run.font.size = Pt(10.5)
            run.bold = i == 0
            if i == 0 or i % 2 == 0:
                shading = OxmlElement("w:shd")
                shading.set(qn("w:fill"), "E3EBF2" if i == 0 else "F5F8FA")
                cell._tc.get_or_add_tcPr().append(shading)


def write_block(doc, block, index):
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
        doc.add_heading(check_text(block.get("text"), f"{field}.text"), level)
    elif kind == "PARAGRAPH":
        doc.add_paragraph(check_text(block.get("text"), f"{field}.text"))
    elif kind in ("BULLET_LIST", "NUMBERED_LIST"):
        write_list(doc, block, field)
    elif kind == "TABLE":
        write_table(doc, block, field)
    elif kind == "PAGE_BREAK":
        doc.add_page_break()
    else:
        raise DocumentError(f"{field}.type 缺失或不支持")


def generate_word(data, output_path):
    path = Path(output_path)
    if path.suffix.lower() != ".docx":
        raise DocumentError("输出文件名必须以 .docx 结尾")
    if not isinstance(data, dict):
        raise DocumentError("文档数据必须是对象")
    title = check_text(data.get("title"), "title")
    blocks = data.get("blocks")
    if not isinstance(blocks, list) or not blocks:
        raise DocumentError("blocks 必须是非空数组")
    if all(isinstance(block, dict) and block.get("type") == "PAGE_BREAK" for block in blocks):
        raise DocumentError("文档不能只有分页符")

    doc = Document()
    configure_styles(doc)
    doc.core_properties.title = title[:255]  # 核心属性有长度限制，正文保留完整标题。
    doc.add_heading(title, level=0)
    for index, block in enumerate(blocks):
        write_block(doc, block, index)

    # 完整写入后再替换目标文件，生成失败时保留原文件。
    path.parent.mkdir(parents=True, exist_ok=True)
    with NamedTemporaryFile(dir=path.parent, suffix=".docx", delete=False) as tmp:
        temporary = Path(tmp.name)
    try:
        doc.save(temporary)
        temporary.replace(path)
    finally:
        temporary.unlink(missing_ok=True)


def main():
    logging.basicConfig(format="%(levelname)s %(message)s")
    parser = argparse.ArgumentParser(description="读取 DocumentData JSON 并生成 Word 文档")
    parser.add_argument("output_path", type=Path, help="输出 .docx 文件路径")
    args = parser.parse_args()
    try:
        generate_word(json.load(sys.stdin.buffer), args.output_path)
    except Exception as exc:
        # 只输出校验提示和异常类型，避免第三方异常将用户正文写入日志。
        reason = str(exc) if isinstance(exc, DocumentError) else "请检查输入 JSON 和输出路径"
        logging.error("生成 Word 失败 file=%r errorType=%s reason=%s",
                      args.output_path.name, type(exc).__name__, reason)
        # DocumentGenerateService 用退出码 3 区分模型数据校验错误和本地生成故障。
        return 3 if isinstance(exc, DocumentError) else 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
