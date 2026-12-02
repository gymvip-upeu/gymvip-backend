"""Offline tests: no local owner credentials, Azure calls or notifications."""
import importlib.util
from pathlib import Path
import unittest


class LocalProviderSecretsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        spec = importlib.util.spec_from_file_location('provider_secrets', Path(__file__).with_name('Import-LocalProviderSecrets.py'))
        cls.module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(cls.module)

    def test_env_values_are_literal_and_equals_are_preserved(self):
        parsed = self.module.parse_env('TOKEN="abc==xyz"\n# comment\nURL=https://example.test\n')
        self.assertEqual('abc==xyz', parsed['TOKEN'])

    def test_duplicates_and_malformed_lines_fail_without_private_values(self):
        for value in ['TOKEN=private-one\nTOKEN=private-two', 'bad private value']:
            with self.assertRaises(self.module.SafeFailure) as error:
                self.module.parse_env(value)
            self.assertNotIn('private',str(error.exception))

    def test_explicit_quarantine_discards_only_unrecognized_assignment(self):
        parsed=self.module.parse_env('APIPERUDEV_TOKEN=valid-test-key\nnot-valid$=never-copy-this\n',quarantine=True)
        self.assertEqual({'APIPERUDEV_TOKEN':'valid-test-key'},parsed)
        with self.assertRaises(self.module.SafeFailure):self.module.parse_env('bad private value',quarantine=True)

    def test_plan_contains_no_values_and_preserves_database_authentication(self):
        source={'APIPERUDEV_TOKEN':'private-provider-key','DB_PASSWORD':'private-db','JWT_SECRET':'private-jwt','PORT':'8081'}
        plan=self.module.build_plan({'core':source,'comms':{}},set())
        self.assertNotIn('private-',str(plan))
        by_name={row['name']:row for row in plan}
        self.assertEqual('IMPORT_MISSING_SECRET',by_name['APIPERUDEV_TOKEN']['action'])
        self.assertEqual('PRESERVE_AZURE',by_name['DB_PASSWORD']['action'])
        self.assertEqual('PRESERVE_AZURE',by_name['JWT_SECRET']['action'])
        self.assertEqual('PRESERVE_AZURE',by_name['PORT']['action'])

    def test_existing_secret_is_never_overwritten(self):
        rows=self.module.build_plan({'core':{'APIPERUDEV_TOKEN':'private-provider-key'},'comms':{}},{'pilot-apiperudev-token'})
        self.assertEqual('KEEP_EXISTING_SECRET',rows[0]['action'])

    def test_malformed_firebase_name_is_not_a_new_binding(self):
        row=self.module.build_plan({'core':{'FIREBASE_SERVICFIREBASE_SERVICE_ACCOUNT_BASE64E_ACCOUNT_BASE64':'private-key'},'comms':{}},set())[0]
        self.assertEqual('INVALID_VARIABLE_NAME',row['action'])

    def test_empty_or_placeholder_secret_is_not_imported(self):
        for value in ['', 'CHANGE_ME', 'your-api-key', '${API_TOKEN}']:
            row=self.module.build_plan({'core':{'APIPERUDEV_TOKEN':value},'comms':{}},set())[0]
            self.assertEqual('SOURCE_NOT_USABLE',row['action'])

    def test_provider_endpoint_must_be_exact_https_without_credentials(self):
        self.assertEqual('https://api.apiperu.dev',self.module.provider_url('https://api.apiperu.dev'))
        self.assertEqual('https://apiperu.dev/api',self.module.provider_url('https://apiperu.dev/api/'))
        for value in ['http://api.apiperu.dev','https://api.apiperu.dev.attacker.test','https://user:secret@api.apiperu.dev','https://api.apiperu.dev?key=private']:
            with self.assertRaises(self.module.SafeFailure):self.module.provider_url(value)

    def test_runtime_patch_changes_only_provider_refs_and_preserves_pilot_boundaries(self):
        app={'location':'westus','identity':{'type':'UserAssigned','userAssignedIdentities':{'identity-id':{}}},'properties':{
            'configuration':{'ingress':{'external':True},'secrets':[{'name':'db-password','keyVaultUrl':'https://kv-gymvip-061cddc.vault.azure.net/secrets/core-db-password'}]},
            'template':{'scale':{'minReplicas':0,'maxReplicas':1},'containers':[{'image':'gymvippilot061cddc.azurecr.io/gymvip-backend@sha256:'+'a'*64,'env':[{'name':'DB_PASSWORD','secretRef':'db-password'},{'name':'PORT','value':'8080'}]}]}}}
        patch=self.module.runtime_body(app,'core',{'APIPERUDEV_TOKEN':'https://kv-gymvip-061cddc.vault.azure.net/secrets/pilot-apiperudev-token/version'},'identity-id',{'APIPERUDEV_ENABLED':'true'})
        template=patch['properties']['template']
        self.assertEqual(app['properties']['template']['scale'],template['scale'])
        self.assertEqual(app['properties']['template']['containers'][0]['image'],template['containers'][0]['image'])
        self.assertIn({'name':'DB_PASSWORD','secretRef':'db-password'},template['containers'][0]['env'])
        self.assertNotIn('ingress',patch['properties']['configuration'])
        self.assertEqual(app['identity'],patch['identity'])
        self.assertEqual(2,len(app['properties']['template']['containers'][0]['env']))

    def test_runtime_patch_rejects_unreviewed_variables(self):
        with self.assertRaises(self.module.SafeFailure):self.module.runtime_body({},'core',{'DB_PASSWORD':'private'},'identity',{})


if __name__=='__main__':unittest.main()
