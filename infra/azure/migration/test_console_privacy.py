import importlib.util
import json
import pathlib
import tempfile
import unittest

spec=importlib.util.spec_from_file_location("pilot_console",pathlib.Path(__file__).with_name("Run-PilotMigration.py"))
tool=importlib.util.module_from_spec(spec)
spec.loader.exec_module(tool)


class ConsolePrivacyTest(unittest.TestCase):
    def test_does_not_release_terminal_echo_or_extra_private_fields(self):
        for report in ({"state":"PREVIEW","password":"never-print"},
                       {"state":"PREVIEW","sourceCounts":{"accounts":"secret"}},
                       {"state":"PREVIEW","fingerprint":"private-value"}):
            with self.assertRaises(RuntimeError):
                tool.safe_report("MIGRATION_REPORT "+json.dumps(report)+"\nMIGRATION_DONE\n")
        with self.assertRaises(RuntimeError):
            tool.safe_report("echoed credential\n")

    def test_requires_complete_single_report(self):
        valid='MIGRATION_REPORT {"state":"PREVIEW","changedRows":2,"sourceCounts":{"accounts":1}}\n'
        with self.assertRaises(RuntimeError):tool.safe_report(valid)
        with self.assertRaises(RuntimeError):tool.safe_report(valid+valid+"MIGRATION_DONE\n")
        self.assertEqual(2,tool.safe_report(valid+"MIGRATION_DONE\n")["changedRows"])

    def test_reports_destination_counts_without_record_values(self):
        value='MIGRATION_REPORT {"state":"PREVIEW","targetCounts":{"clients":1}}\nMIGRATION_DONE\n'
        self.assertEqual({"clients":1},tool.safe_report(value)["targetCounts"])

    def test_terminal_utf8_is_not_corrupted_at_packet_boundary(self):
        text=tool.ConsoleText()
        self.assertEqual("España",text.feed(b'\x00\x01Espa\xc3')+text.feed(b'\x00\x01\xb1a'))
        self.assertEqual("",text.feed(b'\x01private-provider-info'))

    def test_source_file_last_assignment_wins_without_uploading_other_keys(self):
        with tempfile.TemporaryDirectory() as directory:
            path=pathlib.Path(directory)/"private.env"
            path.write_text("DB_JDBC_URL=jdbc:postgresql://localhost/test\nDB_USERNAME=demo\nDB_PASSWORD='example'\nOTHER_SECRET=not-uploaded\nDB_JDBC_URL=jdbc:postgresql://dpg-fixture.oregon-postgres.render.com/test\n")
            result=tool.source_credentials(path)
            self.assertEqual({"url","user","password"},set(result))
            self.assertIn(".render.com",result["url"])
            path.write_text("DB_JDBC_URL=jdbc:postgresql://production.postgres.database.azure.com/db\nDB_USERNAME=x\nDB_PASSWORD=x\n")
            with self.assertRaises(RuntimeError):tool.source_credentials(path)


if __name__=="__main__":unittest.main()
