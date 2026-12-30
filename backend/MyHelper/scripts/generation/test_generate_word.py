import json
import subprocess
import sys
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

from docx import Document

from generate_word import DocumentError, generate_word


class WordScriptTest(unittest.TestCase):
    def setUp(self):
        directory = TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.output = Path(directory.name) / "output" / "测试 报告.docx"
        self.data = {"title": "街景报告", "blocks": [
            {"type": "HEADING", "level": 2, "text": "交通", "items": None},
            {"type": "PARAGRAPH", "text": "第一行\nA & B <原文>", "level": None},
            {"type": "BULLET_LIST", "items": ["地铁", "公交"]},
            {"type": "NUMBERED_LIST", "items": ["购票", "乘车"]},
            {"type": "PAGE_BREAK"},
            {"type": "HEADING", "level": None, "text": "线路表"},
            {"type": "TABLE", "headers": ["编号", "线路"], "rows": [["001", "一号线"], ["002", ""]]},
            {"type": "NUMBERED_LIST", "items": ["出站"]},
        ]}

    def run_script(self, payload):
        return subprocess.run(
            [sys.executable, Path(__file__).with_name("generate_word.py"), self.output],
            input=payload, encoding="utf-8", capture_output=True, timeout=15,
        )

    def test_document_data_and_native_word_structure(self):
        result = self.run_script(json.dumps(self.data, ensure_ascii=False))
        self.assertEqual(result.returncode, 0, result.stderr)
        doc = Document(self.output)
        paragraphs = doc.paragraphs
        self.assertEqual(paragraphs[0].text, "街景报告")
        self.assertEqual(paragraphs[1].style.name, "Heading 2")
        self.assertEqual(paragraphs[2].text, "第一行\nA & B <原文>")
        self.assertEqual(paragraphs[3].style.name, "List Bullet")
        self.assertEqual(paragraphs[5].style.name, "List Number")
        self.assertNotEqual(paragraphs[5]._p.pPr.numPr.numId.val, paragraphs[-1]._p.pPr.numPr.numId.val)
        self.assertEqual(len(doc.element.xpath('//w:br[@w:type="page"]')), 1)
        self.assertEqual(paragraphs[8].style.name, "Heading 1")
        table = doc.tables[0]
        self.assertEqual([[c.text for c in row.cells] for row in table.rows],
                         [["编号", "线路"], ["001", "一号线"], ["002", ""]])
        self.assertTrue(table._tbl.xpath("./w:tr[1]/w:trPr/w:tblHeader"))

    def test_ignores_model_path(self):
        payload = dict(self.data, fileName="../untrusted.docx")
        result = self.run_script(json.dumps(payload))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(self.output.is_file())
        self.assertFalse((self.output.parent.parent / "untrusted.docx").exists())

    def test_invalid_inputs_preserve_existing_file(self):
        self.output.parent.mkdir()
        self.output.write_bytes(b"original")
        for blocks in ([], [None], [{"type": "PAGE_BREAK"}], [{"type": "UNKNOWN"}],
                       [{"type": "HEADING", "level": 4, "text": "标题"}],
                       [{"type": "PARAGRAPH", "text": " "}],
                       [{"type": "BULLET_LIST", "items": []}],
                       [{"type": "NUMBERED_LIST", "items": [None]}],
                       [{"type": "TABLE", "headers": ["一", "二"], "rows": [["缺列"]]}]):
            with self.subTest(blocks=blocks), self.assertRaises(DocumentError):
                generate_word({"title": "报告", "blocks": blocks}, self.output)
        with self.assertRaises(DocumentError):
            generate_word(self.data, self.output.with_suffix(".pdf"))
        self.assertEqual(self.output.read_bytes(), b"original")

    def test_invalid_json_returns_failure_without_content(self):
        result = self.run_script('{"title":"敏感内容",')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("JSONDecodeError", result.stderr)
        self.assertNotIn("敏感内容", result.stderr)
        self.assertFalse(self.output.exists())

    def test_save_failure_cleans_up_temporary_file(self):
        with patch("docx.document.Document.save", side_effect=OSError("save failed")):
            with self.assertRaises(OSError):
                generate_word(self.data, self.output)
        self.assertEqual(list(self.output.parent.iterdir()), [])


if __name__ == "__main__":
    unittest.main()
