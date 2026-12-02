"""A source encoding error must fail before packaging an immutable image."""
from pathlib import Path
import unittest

class SourceEncodingTest(unittest.TestCase):
    def test_java_sources_are_valid_utf8(self):
        repo=Path(__file__).resolve().parents[2]
        files=list((repo/'src').rglob('*.java'))
        self.assertGreater(len(files),0)
        for source in files:
            with self.subTest(path=str(source.relative_to(repo))):
                source.read_bytes().decode('utf-8')

if __name__=='__main__':unittest.main()
