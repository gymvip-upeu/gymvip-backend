"""Offline policy/privacy tests; never calls Azure, GitHub, Maven or a registry."""
import importlib.util
import contextlib
import io
import json
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET
import unittest
import inspect
import tempfile
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("pilot_image", Path(__file__).with_name("Build-ExistingPilotImage.py"))
operator = importlib.util.module_from_spec(spec)

class ImageOperatorPrivacyTest(unittest.TestCase):
    def test_portal_cannot_be_added_to_the_private_communications_service(self):
        output=io.StringIO()
        with patch.object(operator,'source_gate') as source, contextlib.redirect_stdout(output):
            result=operator.main(['--service','comms','--source-sha','a'*40,'--portal-source-sha','b'*40])
        self.assertEqual(2,result);source.assert_not_called()
        self.assertEqual('PORTAL_CORE_ONLY',json.loads(output.getvalue())['code'])
    def test_portal_profile_rejects_a_second_unverified_extra_directory(self):
        repo=Path(__file__).resolve().parents[2];ns={'m':'http://maven.apache.org/POM/4.0.0'}
        root=ET.parse(repo/'pom.xml').getroot()
        profile=next(p for p in root.findall('m:profiles/m:profile',ns) if p.findtext('m:id',namespaces=ns)=='azure-pilot-portal')
        paths=profile.find('m:build/m:plugins/m:plugin/m:configuration/m:extraDirectories/m:paths',ns)
        extra=ET.SubElement(paths,'{'+ns['m']+'}path');extra.text='unverified-fixture'
        target=(repo/'target').resolve()
        with tempfile.TemporaryDirectory(prefix='portal-profile-test-',dir=target) as temporary:
            folder=Path(temporary).resolve();self.assertEqual(target,folder.parent)
            ET.ElementTree(root).write(folder/'pom.xml',encoding='utf-8')
            with self.assertRaises(operator.SafeFailure):operator.validate_portal_profile(folder)
    def test_portal_has_a_separate_opt_in_profile_and_public_provenance_labels(self):
        self.assertIn('portal', inspect.signature(operator.maven_command).parameters)
        portal={'sourceSha':'b'*40,'artifactDigest':'sha256:'+'c'*64,'directory':Path('target/verified-fixture')}
        command=operator.maven_command('mvn',Path('settings.xml'),'a'*40,portal)
        self.assertIn('-Pazure-pilot-image,azure-pilot-portal',command)
        self.assertFalse(any(arg.startswith('-Djib.container.labels=') for arg in command))
    def test_verified_bundle_is_the_only_portal_input_in_the_maven_child(self):
        self.assertIn('portal',inspect.signature(operator.maven_environment).parameters)
        portal={'sourceSha':'b'*40,'artifactDigest':'sha256:'+'c'*64,'directory':Path('target/verified-fixture')}
        child=operator.maven_environment({'GYMVIP_VERIFIED_PORTAL':'untrusted','DB_PASSWORD':'private'},'fixture-token','core','a'*40,portal)
        self.assertEqual(str(portal['directory']),child.get('GYMVIP_VERIFIED_PORTAL'))
        self.assertEqual('b'*40,child.get('GYMVIP_PORTAL_SOURCE_SHA'))
        self.assertEqual('a'*40,child.get('GYMVIP_BACKEND_SOURCE_SHA'))
        self.assertEqual(portal['artifactDigest'],child.get('GYMVIP_PORTAL_ARTIFACT_DIGEST'))
        self.assertNotIn('DB_PASSWORD',child)
    def test_portal_profile_adds_no_paid_services_or_application_source_files(self):
        root=ET.parse(Path(__file__).resolve().parents[2]/'pom.xml').getroot();ns={'m':'http://maven.apache.org/POM/4.0.0'}
        profiles={p.findtext('m:id',namespaces=ns):p for p in root.findall('m:profiles/m:profile',ns)}
        self.assertIn('azure-pilot-portal',profiles)
        profile=profiles['azure-pilot-portal']
        prefix='m:build/m:plugins/m:plugin/m:configuration/'
        self.assertEqual('${env.GYMVIP_VERIFIED_PORTAL}',profile.findtext(prefix+'m:extraDirectories/m:paths/m:path/m:from',namespaces=ns))
        self.assertEqual('/app/portal',profile.findtext(prefix+'m:extraDirectories/m:paths/m:path/m:into',namespaces=ns))
        self.assertEqual('true',profile.findtext(prefix+'m:container/m:environment/m:GYMVIP_PORTAL_ENABLED',namespaces=ns))
        self.assertIsNone(profile.find(prefix+'m:from',ns))

    @classmethod
    def setUpClass(cls):
        spec.loader.exec_module(operator)

    def test_settings_contains_only_environment_reference(self):
        text = operator.maven_settings()
        self.assertIn("${env.GYMVIP_ACR_TOKEN}", text)
        self.assertNotIn("qa-private-token", text)
        self.assertNotIn("GYMVIP_ACR_ACCESS_TOKEN", text)

    def test_actual_service_profiles_isolate_clean_from_migration_evidence(self):
        workspace=Path(__file__).resolve().parents[3]
        ns={'m':'http://maven.apache.org/POM/4.0.0'}
        for folder in ('gymvip-backend','gymvip-comunicaciones'):
            if not (workspace/folder/'pom.xml').exists():continue
            root=ET.parse(workspace/folder/'pom.xml').getroot()
            profile=next(p for p in root.findall('m:profiles/m:profile',ns) if p.findtext('m:id',namespaces=ns)=='azure-pilot-image')
            with self.subTest(service=folder):
                self.assertEqual('${project.basedir}/target/pilot-image-build',profile.findtext('m:build/m:directory',namespaces=ns))

    def test_image_build_has_a_fixed_bounded_memory_budget(self):
        env=operator.maven_environment({'MAVEN_OPTS':'-Xmx99g'},'fixture-token','core','a'*40)
        self.assertEqual('-Xms128m -Xmx768m -XX:ActiveProcessorCount=2',env.get('MAVEN_OPTS'))

    def test_maven_receives_tokens_only_in_child_environment(self):
        child = operator.maven_environment({"PATH": "safe", "DB_PASSWORD": "private", "MAVEN_ARGS": "-X", "JAVA_TOOL_OPTIONS": "-Dunsafe=true"}, "qa-private-token", "core", "a" * 40)
        command = operator.maven_command("mvn", Path("settings.xml"), "a" * 40)
        self.assertEqual("qa-private-token", child["GYMVIP_ACR_TOKEN"])
        self.assertEqual("qa-private-token", child["GYMVIP_ACR_ACCESS_TOKEN"])
        self.assertNotIn("qa-private-token", " ".join(command))
        self.assertFalse({"DB_PASSWORD", "MAVEN_ARGS", "JAVA_TOOL_OPTIONS"} & child.keys())
        self.assertNotIn("jib.to.auth.password", " ".join(command))
        self.assertIn("clean", command)

    def test_source_rejects_dirty_application_and_ignored_build_input(self):
        with self.assertRaises(operator.SafeFailure): operator.validate_worktree(" M src/main/resources/application.yml\0", "")
        with self.assertRaises(operator.SafeFailure): operator.validate_worktree("", "src/main/resources/private.env\0")
        operator.validate_worktree("?? graphify-out/graph.json\0", "")

    def test_latest_failed_ci_cannot_be_hidden_by_older_success(self):
        sha = "a" * 40
        runs = [{"id": 2, "head_sha": sha, "event": "push", "status": "completed", "conclusion": "failure"},
                {"id": 1, "head_sha": sha, "event": "push", "status": "completed", "conclusion": "success"}]
        with self.assertRaises(operator.SafeFailure): operator.approved_ci(runs, sha)
        self.assertEqual(1, operator.approved_ci(runs[1:], sha))

    def test_source_gate_locally_filters_recent_runs_when_server_sha_filter_is_empty(self):
        sha='a'*40
        expected={'id':42,'head_sha':sha,'event':'push','status':'completed','conclusion':'success'}
        foreign={'id':43,'head_sha':'b'*40,'event':'push','status':'completed','conclusion':'success'}
        def command(args,*_args):
            path=args[-1]
            if '/compare/' in path:return {'status':'identical','merge_base_commit':{'sha':sha}}
            if '/actions/workflows/ci.yml/runs?' in path:
                return {'workflow_runs':[] if 'head_sha=' in path else [foreign,expected]}
            if '/actions/variables?' in path:return {'variables':[]}
            raise AssertionError('Unexpected offline command')
        def capture(args,*_args,**_kwargs):
            return sha if args[:3]==['git','rev-parse','HEAD'] else ''
        with patch.object(operator,'capture',side_effect=capture), patch.object(operator,'command_json',side_effect=command), patch.object(operator,'validate_profile'):
            try:result=operator.source_gate(Path('.'),'core',sha)
            except operator.SafeFailure:self.fail('The independently verified matching run must be selected locally')
        self.assertEqual((42,False),result)

    def test_registry_must_be_exact_existing_pilot(self):
        operator.validate_registry({"id": operator.REGISTRY_ID, "loginServer": operator.REGISTRY_HOST, "provisioningState": "Succeeded"})
        with self.assertRaises(operator.SafeFailure): operator.validate_registry({"id": operator.REGISTRY_ID, "loginServer": "other.azurecr.io", "provisioningState": "Succeeded"})

    def test_process_failure_never_exposes_arguments_or_provider_output(self):
        failure = subprocess.CompletedProcess(["tool"], 1, "qa-private-token", "private provider body")
        with patch.object(operator.subprocess, "run", return_value=failure):
            with self.assertRaises(operator.SafeFailure) as caught: operator.capture(["tool"], Path("."), "SAFE_CODE")
        self.assertEqual("SAFE_CODE", str(caught.exception))
        self.assertNotIn("private", str(caught.exception))

    def test_capture_resolves_windows_cmd_without_building_a_shell_string(self):
        executable = "C:/Program Files/Azure/az.cmd"
        arguments = ["az", "acr", "show", "--name", "existing-pilot"]
        success = subprocess.CompletedProcess(arguments, 0, "{}", "")
        with patch.object(operator.shutil, "which", return_value=executable), \
             patch.object(operator.subprocess, "run", return_value=success) as run:
            self.assertEqual("{}", operator.capture(arguments, Path("."), "SAFE_CODE"))
        self.assertEqual([executable, *arguments[1:]], run.call_args.args[0])
        self.assertFalse(run.call_args.kwargs.get("shell", False))
        self.assertEqual("az", arguments[0])

    def test_existing_tag_is_never_replaced_and_unknown_status_fails_closed(self):
        with patch.object(operator, "registry_request", return_value=(200, {"Docker-Content-Digest": "sha256:" + "b" * 64}, {})):
            with self.assertRaises(operator.SafeFailure): operator.require_absent_tag("core", "a" * 40, "qa-private-token")
        with patch.object(operator, "registry_request", return_value=(403, {}, {})):
            with self.assertRaises(operator.SafeFailure): operator.require_absent_tag("core", "a" * 40, "qa-private-token")
        with patch.object(operator, "registry_request", return_value=(404, {}, {})):
            operator.require_absent_tag("core", "a" * 40, "qa-private-token")

    def test_default_mode_never_builds_publishes_or_prints_tokens(self):
        registry = {"id": operator.REGISTRY_ID, "loginServer": operator.REGISTRY_HOST, "provisioningState": "Succeeded"}
        output = io.StringIO()
        with patch.object(operator, "source_gate", return_value=(123, False)), \
             patch.object(operator, "command_json", return_value=registry), \
             patch.object(operator, "acr_tokens", return_value=("qa-private-refresh", "qa-private-access")), \
             patch.object(operator, "require_absent_tag"), patch.object(operator, "publish") as publish, contextlib.redirect_stdout(output):
            self.assertEqual(0, operator.main(["--service", "core", "--source-sha", "a" * 40]))
        publish.assert_not_called()
        self.assertFalse(json.loads(output.getvalue())["published"])
        self.assertNotIn("qa-private", output.getvalue())

    def test_publication_gate_fails_before_any_process_or_file_change(self):
        with patch.dict(operator.os.environ, {}, clear=True), patch.object(operator, "capture") as capture:
            with self.assertRaises(operator.SafeFailure): operator.publish(Path("."), "core", "a" * 40, "private", "private", "mvn")
        capture.assert_not_called()

    def test_token_exchange_is_in_memory_and_never_in_cli_arguments(self):
        aad = {"accessToken": "qa-private-aad", "tenant": "11111111-1111-1111-1111-111111111111"}
        with patch.object(operator, "command_json", return_value=aad) as command, \
             patch.object(operator, "registry_request", side_effect=[(200, {}, {"refresh_token": "qa-private-refresh"}), (200, {}, {"access_token": "qa-private-access"})]) as request:
            self.assertEqual(("qa-private-refresh", "qa-private-access"), operator.acr_tokens(Path("."), "core"))
        self.assertNotIn("qa-private", str(command.call_args))
        self.assertEqual("qa-private-aad", request.call_args_list[0].kwargs["form"]["access_token"])
        self.assertEqual("qa-private-refresh", request.call_args_list[1].kwargs["form"]["refresh_token"])

    def test_enabled_oidc_workflow_is_preferred_without_dispatch(self):
        values = {"AZURE_PILOT_PUBLISH_ENABLED": "true", "AZURE_PILOT_BUILD_CLIENT_ID": "configured", "AZURE_PILOT_TENANT_ID": "configured", "AZURE_PILOT_SUBSCRIPTION_ID": "configured"}
        self.assertTrue(operator.prefer_workflow("core", values))
        self.assertFalse(operator.prefer_workflow("comms", values))
        self.assertFalse(operator.prefer_workflow("core", {}))

if __name__ == "__main__": unittest.main()
