"""Create synthetic Word and text PDF fixtures for the container smoke test."""
from pathlib import Path
import os
import sys
from zipfile import ZIP_DEFLATED, ZipFile


directory = Path(sys.argv[1])
fixtures = Path(__file__).resolve().parents[2] / "backend/src/test/resources/cv"
documents = []
for name in ("polish-two-columns", "english-technical"):
    docx = directory / (name + ".docx")
    with ZipFile(docx, "w", ZIP_DEFLATED) as archive:
        for part in sorted((fixtures / "package").rglob("*")):
            if part.is_file():
                archive.write(part, part.relative_to(fixtures / "package"))
        archive.write(fixtures / (name + ".xml"), "word/document.xml")
    documents.append(docx)

# A single page containing selectable text with a standard Helvetica font.
stream = b"BT /F1 14 Tf 50 700 Td (Technical Skills) Tj 0 -18 Td (Terraform, RabbitMQ) Tj ET"
objects = [
    b"<< /Type /Catalog /Pages 2 0 R >>",
    b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
    b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R "
    b"/Resources << /Font << /F1 5 0 R >> >> >>",
    b"<< /Length %d >>\nstream\n%s\nendstream" % (len(stream), stream),
    b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
]
pdf = bytearray(b"%PDF-1.4\n")
offsets = []
for index, obj in enumerate(objects, 1):
    offsets.append(len(pdf))
    pdf += b"%d 0 obj\n%s\nendobj\n" % (index, obj)
xref = len(pdf)
pdf += b"xref\n0 %d\n0000000000 65535 f \n" % (len(offsets) + 1)
for offset in offsets:
    pdf += b"%010d 00000 n \n" % offset
pdf += b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (len(offsets) + 1, xref)
documents.append(directory / "technical-skills.pdf")
documents[-1].write_bytes(pdf)
documents.append(directory / "malformed.pdf")
documents[-1].write_bytes(b"%PDF-1.4\ninvalid synthetic fixture\n")
for document in documents:
    document.chmod(0o644)
    os.utime(document, (946684800, 946684800))
