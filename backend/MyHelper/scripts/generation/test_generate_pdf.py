import json
import os
import subprocess
import sys
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

from pypdf import PdfReader

from generate_pdf import DocumentError, generate_pdf


class PdfScriptTest(unittest.TestCase):
    def setUp(self):
        directory = TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.output = Path(directory.name) / "output" / "测试 报告.pdf"
        self.data = {"title": "街景报告", "blocks": [
            {"type": "HEADING", "level": 2, "text": "交通", "items": None},
            {"type": "PARAGRAPH", "text": "第一行\nA & B <b>原文</b>", "level": None},
            {"type": "BULLET_LIST", "items": ["地铁", "公交"]},
            {"type": "NUMBERED_LIST", "items": ["购票", "乘车"]},
            {"type": "PAGE_BREAK"},
            {"type": "HEADING", "level": None, "text": "线路表"},
            {"type": "TABLE", "headers": ["编号", "线路"], "rows": [["001", "一号线"], ["002", ""]]},
            {"type": "NUMBERED_LIST", "items": ["出站"]},
        ]}

    def run_script(self, payload):
        return subprocess.run(
            [sys.executable, Path(__file__).with_name("generate_pdf.py"), self.output],
            input=payload, encoding="utf-8", capture_output=True, timeout=15,
        )

    def test_six_blocks_pagination_and_embedded_font(self):
        result = self.run_script(json.dumps(self.data, ensure_ascii=False))
        self.assertEqual(result.returncode, 0, result.stderr)
        pdf = PdfReader(self.output)
        self.assertEqual(pdf.metadata.title, "街景报告")
        self.assertEqual(len(pdf.pages), 2)
        first, second = (page.extract_text() for page in pdf.pages)
        for value in ("街景报告", "交通", "第一行", "A & B <b>原文</b>", "地铁", "公交", "2. 乘车"):
            self.assertIn(value, first)
        for value in ("线路表", "编号", "001", "一号线", "1. 出站"):
            self.assertIn(value, second)
        fonts = pdf.pages[0]["/Resources"]["/Font"]
        self.assertTrue(any("/FontFile2" in font.get_object()["/FontDescriptor"]
                            for font in fonts.values() if "/FontDescriptor" in font.get_object()))

    def test_ignores_model_path(self):
        payload = dict(self.data, fileName="../untrusted.pdf")
        result = self.run_script(json.dumps(payload))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(self.output.is_file())
        self.assertFalse((self.output.parent.parent / "untrusted.pdf").exists())

    def test_long_table_repeats_headers_and_preserves_rows(self):
        table = {"type": "TABLE", "headers": ["编号", "位置"],
                 "rows": [[f"ID{i:03}", "十字路口"] for i in range(100)]}
        generate_pdf({"title": "路线", "blocks": [table]}, self.output)
        pages = [page.extract_text() for page in PdfReader(self.output).pages]
        self.assertGreater(len(pages), 1)
        for page in pages:
            self.assertIn("编号", page)
        text = "".join(pages)
        for i in range(100):
            self.assertEqual(text.count(f"ID{i:03}"), 1)

    def test_bad_json_and_invalid_block_return_three_without_overwriting_output(self):
        self.output.parent.mkdir()
        self.output.write_bytes(b"original")
        bad = {"title": "私密内容", "blocks": [{"type": "TABLE", "headers": ["项目"], "rows": [[]]}]}
        for payload in ('{"title":"私密内容",', json.dumps(bad, ensure_ascii=False)):
            result = self.run_script(payload)
            self.assertEqual(result.returncode, 3, result.stderr)
            self.assertNotIn("私密内容", result.stderr)
            self.assertEqual(self.output.read_bytes(), b"original")

    def test_invalid_fields_are_rejected(self):
        for blocks in ([], [None], [{"type": "PAGE_BREAK"}], [{"type": "UNKNOWN"}],
                       [{"type": "HEADING", "level": 0, "text": "标题"}],
                       [{"type": "PARAGRAPH", "text": " "}],
                       [{"type": "NUMBERED_LIST", "items": [None]}],
                       [{"type": "BULLET_LIST", "items": []}]):
            with self.subTest(blocks=blocks), self.assertRaises(DocumentError):
                generate_pdf({"title": "报告", "blocks": blocks}, self.output)
        self.assertFalse(self.output.exists())

    def test_missing_font_reports_local_failure(self):
        with patch.dict(os.environ, DOCUMENT_PDF_FONT=str(self.output.parent / "missing.ttf")):
            result = self.run_script(json.dumps(self.data))
        self.assertEqual(result.returncode, 1)
        self.assertIn("DOCUMENT_PDF_FONT", result.stderr)
        self.assertFalse(self.output.exists())

    def test_build_failure_cleans_up_temporary_file(self):
        with patch("generate_pdf.SimpleDocTemplate.build", side_effect=OSError("build failed")):
            with self.assertRaises(OSError):
                generate_pdf(self.data, self.output)
        self.assertEqual(list(self.output.parent.iterdir()), [])


if __name__ == "__main__":
    unittest.main()
