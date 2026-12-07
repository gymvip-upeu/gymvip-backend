"""Offline artifact trust-boundary tests. No Azure/GitHub/network calls."""
import copy
import hashlib
import json
from pathlib import Path
import stat
import tempfile
import unittest
import warnings
import zipfile
from ApprovedPortalArtifact import get_approved_artifact, inspect_archive, prepared_bundle, PortalArtifactError

SHA = 'a' * 40
def fixture():
    root = Path(__file__).resolve().parents[2] / 'src/test/resources/portal-fixture'
    manifest = json.loads((root / 'portal-manifest.json').read_text())
    content = {'dist/' + row['path']: (root / row['path']).read_bytes() for row in manifest['files']}
    return manifest, content

class ArchiveTest(unittest.TestCase):
    def setUp(self):
        self.target = (Path(__file__).resolve().parents[2] / 'target').resolve()
        self.target.mkdir(exist_ok=True)
        self.temporary = tempfile.TemporaryDirectory(prefix='portal-test-', dir=self.target)
        self.folder = Path(self.temporary.name).resolve()
        self.assertEqual(self.folder.parent, self.target)
    def tearDown(self):
        self.assertEqual(self.folder.resolve().parent, self.target)
        self.temporary.cleanup()
    def archive(self, edit=None, extra=None, symlink=False, duplicate=False):
        manifest, files = fixture()
        if edit: edit(manifest, files)
        path = self.folder / 'fixture.zip'
        with warnings.catch_warnings(), zipfile.ZipFile(path, 'w', zipfile.ZIP_DEFLATED) as z:
            warnings.simplefilter('ignore', UserWarning)
            z.writestr('portal-manifest.json', json.dumps(manifest))
            for name, data in files.items():
                if symlink and name.endswith('.js'):
                    info = zipfile.ZipInfo(name); info.create_system = 3; info.external_attr = (stat.S_IFLNK | 0o777) << 16
                    z.writestr(info, data)
                else: z.writestr(name, data)
            if extra: z.writestr(*extra)
            if duplicate: z.writestr('portal-manifest.json', json.dumps(manifest))
        return path, 'sha256:' + hashlib.sha256(path.read_bytes()).hexdigest()
    def test_verified_bytes_and_complete_inventory(self):
        path, digest = self.archive()
        result = inspect_archive(path, SHA, digest)
        self.assertEqual(SHA, result.get('manifest', {}).get('sourceSha'))
        self.assertEqual(b'const portal = true;', result.get('files', {}).get('dist/assets/app-12345678.js'))
    def test_zip_digest_is_bound_to_github_metadata(self):
        path, _ = self.archive()
        with self.assertRaises(PortalArtifactError): inspect_archive(path, SHA, 'sha256:' + '0' * 64)
    def test_unlisted_private_files_traversal_and_absolute_paths_are_rejected(self):
        for name in ['dist/.env', '../outside', '/absolute', 'C:/absolute', 'dist\\escape.js']:
            with self.subTest(name=name):
                path, digest = self.archive(extra=(name, 'private fixture'))
                with self.assertRaises(PortalArtifactError): inspect_archive(path, SHA, digest)
    def test_duplicate_zip_members_are_rejected(self):
        path, digest = self.archive(duplicate=True)
        with self.assertRaises(PortalArtifactError): inspect_archive(path, SHA, digest)
    def test_symbolic_links_are_rejected(self):
        path, digest = self.archive(symlink=True)
        with self.assertRaises(PortalArtifactError): inspect_archive(path, SHA, digest)
    def test_tampered_bytes_and_missing_file_are_rejected(self):
        edits = [lambda m,f: f.update({'dist/index.html': b'changed'}), lambda m,f: f.pop('dist/index.html')]
        for edit in edits:
            path, digest = self.archive(edit)
            with self.assertRaises(PortalArtifactError): inspect_archive(path, SHA, digest)
    def test_dirty_source_foreign_sha_and_nonrelative_api_are_rejected(self):
        for key, value in [('sourceTreeClean', False), ('sourceSha', 'b'*40), ('apiBaseUrl', 'https://foreign.example.test')]:
            path, digest = self.archive(lambda m,f: m.update({key:value}))
            with self.assertRaises(PortalArtifactError): inspect_archive(path, SHA, digest)
    def test_rest_aliases_and_error_handler_cannot_become_spa_routes(self):
        for route in ['/api/v1/accounts','/system/status','/health','/actuator','/error']:
            path, digest = self.archive(lambda m,f: m['routes'].append(route))
            with self.assertRaises(PortalArtifactError): inspect_archive(path, SHA, digest)
    def test_header_injection_and_unknown_headers_are_rejected(self):
        for key, value in [('Set-Cookie','private=forbidden'), ('Referrer-Policy','safe\r\nInjected: yes')]:
            path, digest = self.archive(lambda m,f: m['headers'].update({key:value}))
            with self.assertRaises(PortalArtifactError): inspect_archive(path, SHA, digest)
    def test_invalid_size_and_boolean_integer_are_rejected(self):
        for size in [0, True, 20_000_001]:
            path, digest = self.archive(lambda m,f: m['files'][0].update({'sizeBytes':size}))
            with self.assertRaises(PortalArtifactError): inspect_archive(path, SHA, digest)
    def test_staging_is_bounded_to_target_and_removed_after_use(self):
        path,digest=self.archive()
        receipt={'sourceSha':SHA,'artifactDigest':digest,'artifactId':9}
        repo=self.folder/'repository';repo.mkdir()
        def download(_receipt,destination): destination.write_bytes(path.read_bytes())
        with prepared_bundle(repo,receipt,download) as staged:
            directory=staged['directory']
            self.assertTrue(directory.is_relative_to(repo/'target'))
            self.assertNotIn('pilot-image-build',directory.parts)
            self.assertEqual(b'const portal = true;',(directory/'dist/assets/app-12345678.js').read_bytes())
            self.assertEqual({'portal-manifest.json','dist'}, {p.name for p in directory.iterdir()})
        self.assertFalse(directory.exists())
    def test_tampered_download_never_yields_a_bundle(self):
        path,digest=self.archive()
        receipt={'sourceSha':SHA,'artifactDigest':digest,'artifactId':9}
        repo=self.folder/'repository';repo.mkdir()
        def download(_receipt,destination): destination.write_bytes(b'not an artifact')
        with self.assertRaises(PortalArtifactError):
            with prepared_bundle(repo,receipt,download): self.fail('Untrusted bytes reached Maven')
        self.assertEqual([],list((repo/'target').iterdir()))

class ProvenanceTest(unittest.TestCase):
    def setUp(self):
        self.compare = {'status':'identical','merge_base_commit':{'sha':SHA}}
        self.runs = [{'id':7,'head_sha':SHA,'event':'push','status':'completed','conclusion':'success'}]
        self.artifact = {'id':9,'name':'azure-portal-'+SHA,'expired':False,'digest':'sha256:'+'c'*64,
                         'size_in_bytes':1024,'workflow_run':{'id':7,'head_sha':SHA}}
        self.artifacts = [self.artifact]
    def query(self, path):
        if '/compare/' in path: return self.compare
        if '/workflows/ci.yml/runs?' in path: return {'workflow_runs':self.runs}
        if '/runs/7/artifacts?' in path: return {'artifacts':self.artifacts}
        raise AssertionError('Unexpected offline request')
    def ci(self, runs, sha):
        selected = [r for r in runs if r['head_sha']==sha and r['event'] in ('push','pull_request')]
        if not selected: raise ValueError('no CI')
        latest = max(selected,key=lambda r:r['id'])
        if latest['status']!='completed' or latest['conclusion']!='success': raise ValueError('bad CI')
        return latest['id']
    def test_source_and_artifact_are_bound_to_same_approved_run(self):
        receipt = get_approved_artifact(SHA,self.query,self.ci)
        self.assertEqual(9, receipt.get('artifactId'))
        self.assertEqual(7, receipt.get('ciRun'))
        self.assertEqual(SHA, receipt.get('sourceSha'))
    def test_unmerged_source_is_rejected(self):
        self.compare['status']='behind'
        with self.assertRaises(PortalArtifactError): get_approved_artifact(SHA,self.query,self.ci)
    def test_latest_failed_ci_cannot_be_hidden_by_old_success(self):
        self.runs.append({**self.runs[0],'id':8,'conclusion':'failure'})
        with self.assertRaises(PortalArtifactError): get_approved_artifact(SHA,self.query,self.ci)
    def test_expired_wrong_source_wrong_run_or_digest_are_rejected(self):
        for update in [{'expired':True},{'workflow_run':{'id':6,'head_sha':SHA}},
                       {'workflow_run':{'id':7,'head_sha':'b'*40}},{'digest':'invalid'}]:
            self.artifacts=[{**self.artifact,**update}]
            with self.assertRaises(PortalArtifactError): get_approved_artifact(SHA,self.query,self.ci)
    def test_missing_or_ambiguous_artifact_is_rejected(self):
        for values in [[],[self.artifact,copy.deepcopy(self.artifact)]]:
            self.artifacts=values
            with self.assertRaises(PortalArtifactError): get_approved_artifact(SHA,self.query,self.ci)
    def test_full_sha_is_required_before_any_network_query(self):
        def forbidden(_): raise AssertionError('must reject before request')
        with self.assertRaises(PortalArtifactError): get_approved_artifact('develop',forbidden,self.ci)
    def test_provider_errors_never_escape_with_private_output(self):
        def failure(_): raise RuntimeError('private provider fixture token')
        with self.assertRaises(PortalArtifactError) as caught: get_approved_artifact(SHA,failure,self.ci)
        self.assertNotIn('private',str(caught.exception))

if __name__=='__main__': unittest.main()
