"""Prepare or publish one CI-approved image to the EXISTING pilot ACR, without Docker.

Default: read-only validation/plan. Publication requires --publish AND the explicit
GYMVIP_PILOT_PUBLISH_APPROVED=EXCLUSIVE_EXISTING_ACR_ONLY environment gate. Use an
exclusive publishing window: the ACR/Jib absence check is not an atomic create-if-
absent operation. Existing SHA tags are always rejected; a newly published tag is
locked against future writes/deletion and the exact digest is verified.

Examples (run in the official service checkout; never supplies credentials):
  python infra/azure/Build-ExistingPilotImage.py --service core --source-sha FULL_SHA
  python infra/azure/Build-ExistingPilotImage.py --service core --source-sha FULL_SHA --publish

No login, provisioning, ACR Tasks, remote builds, runtime deployment or database
operations. An enabled existing OIDC workflow is preferred, never auto-dispatched.
All subprocess output stays private; only allowlisted status codes/references exit.
Maven's temporary settings contains an environment placeholder, never a token.
The existing POM also needs GYMVIP_ACR_ACCESS_TOKEN, set only in the Maven child.

Primary contracts:
https://github.com/GoogleContainerTools/jib/blob/v3.5.2-maven/jib-maven-plugin/README.md#using-maven-settings
https://maven.apache.org/settings.html
https://github.com/Azure/acr/blob/main/docs/AAD-OAuth.md
https://learn.microsoft.com/en-us/rest/api/registry-dataplane/container-registry/update-tag-attributes
"""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
from contextlib import nullcontext
from ApprovedPortalArtifact import PortalArtifactError, get_approved_artifact, prepared_bundle

REGISTRY = "gymvippilot061cddc"
REGISTRY_HOST = REGISTRY + ".azurecr.io"
SUBSCRIPTION = "061cddc6-f259-4a36-a20d-fc0cbda8d8c8"
REGISTRY_ID = f"/subscriptions/{SUBSCRIPTION}/resourceGroups/rg-gymvip/providers/Microsoft.ContainerRegistry/registries/{REGISTRY}"
SERVICES = {"core": ("gymvip-backend", "gymvip-upeu/gymvip-backend"),
            "comms": ("gymvip-comunicaciones", "gymvip-upeu/gymvip-ms-comunicaciones")}
SHA = re.compile(r"[a-f0-9]{40}")
DIGEST = re.compile(r"sha256:[a-f0-9]{64}")

class SafeFailure(Exception):
    """Only fixed, non-sensitive codes may cross the operator boundary."""

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise SafeFailure("REGISTRY_REDIRECT_REJECTED")

def capture(command, cwd, code, env=None, timeout=120):
    try:
        # CreateProcess does not apply PATHEXT to a bare `az` on Windows.
        # Keep argv structured and resolve the installed .cmd/.exe, without a shell string.
        executable = shutil.which(command[0], path=(env if env is not None else os.environ).get("PATH"))
        resolved = [executable or command[0], *command[1:]]
        result = subprocess.run(resolved, cwd=cwd, env=env, stdin=subprocess.DEVNULL,
                                stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                text=True, encoding="utf-8", errors="replace", timeout=timeout, check=False)
    except (OSError, subprocess.SubprocessError):
        raise SafeFailure(code) from None
    if result.returncode:
        raise SafeFailure(code)
    return result.stdout

def command_json(command, cwd, code):
    try:
        value = json.loads(capture(command, cwd, code))
    except (ValueError, TypeError):
        raise SafeFailure(code) from None
    return value

def validate_worktree(status, ignored):
    # Generated graphs and this standalone operator cannot alter the image inputs.
    permitted = ("graphify-out/",)
    exact = {"infra/azure/Build-ExistingPilotImage.py", "infra/azure/test_existing_pilot_image.py"}
    entries = iter(status.split("\0"))
    for entry in entries:
        if not entry: continue
        if len(entry) < 4: raise SafeFailure("WORKTREE_NOT_CLEAN")
        state, name = entry[:2], entry[3:]
        if "R" in state or "C" in state: raise SafeFailure("WORKTREE_NOT_CLEAN")
        if name not in exact and not name.startswith(permitted): raise SafeFailure("WORKTREE_NOT_CLEAN")
    if ignored.strip("\0\r\n "):
        raise SafeFailure("IGNORED_BUILD_INPUT_REJECTED")

def approved_ci(runs, sha):
    matching = [run for run in runs if run.get("head_sha") == sha and run.get("event") in ("push", "pull_request")]
    if not matching: raise SafeFailure("CI_FOR_EXACT_SHA_REQUIRED")
    newest = max(matching, key=lambda run: run.get("id", 0))
    if newest.get("status") != "completed" or newest.get("conclusion") != "success":
        raise SafeFailure("LATEST_CI_NOT_APPROVED")
    return newest["id"]

def prefer_workflow(service, values):
    required = ("AZURE_PILOT_BUILD_CLIENT_ID", "AZURE_PILOT_TENANT_ID", "AZURE_PILOT_SUBSCRIPTION_ID")
    return service == "core" and values.get("AZURE_PILOT_PUBLISH_ENABLED") == "true" and all(values.get(key) for key in required)

def validate_registry(value):
    if not isinstance(value, dict) or value.get("id", "").lower() != REGISTRY_ID.lower() or value.get("loginServer") != REGISTRY_HOST or value.get("provisioningState") != "Succeeded":
        raise SafeFailure("EXISTING_PILOT_REGISTRY_NOT_VERIFIED")

def maven_settings():
    return ('<settings xmlns="http://maven.apache.org/SETTINGS/1.2.0"><servers><server>'
            f'<id>{REGISTRY_HOST}</id><username>00000000-0000-0000-0000-000000000000</username>'
            '<password>${env.GYMVIP_ACR_TOKEN}</password></server></servers></settings>')

def maven_environment(parent, token, service, sha, portal=None):
    allowed = {"PATH", "JAVA_HOME", "SystemRoot", "SYSTEMROOT", "WINDIR", "COMSPEC", "PATHEXT",
               "USERPROFILE", "HOMEDRIVE", "HOMEPATH", "APPDATA", "LOCALAPPDATA", "TEMP", "TMP", "HOME", "LANG", "LC_ALL"}
    child = {key: value for key, value in parent.items() if key in allowed}
    child.update({"GYMVIP_ACR_TOKEN": token, "GYMVIP_ACR_ACCESS_TOKEN": token,
                  "GYMVIP_PILOT_IMAGE": f"{REGISTRY_HOST}/{SERVICES[service][0]}:{sha}",
                  "MAVEN_OPTS": "-Xms128m -Xmx768m -XX:ActiveProcessorCount=2",
                  "MAVEN_SKIP_RC": "true", "CI": "true"})
    if portal is not None:
        if service != 'core': raise SafeFailure('PORTAL_CORE_ONLY')
        child.update({'GYMVIP_VERIFIED_PORTAL':str(portal['directory']),
                      'GYMVIP_PORTAL_SOURCE_SHA':portal['sourceSha'],
                      'GYMVIP_PORTAL_ARTIFACT_DIGEST':portal['artifactDigest'],
                      'GYMVIP_BACKEND_SOURCE_SHA':sha})
    return child

def maven_command(executable, settings, sha, portal=None):
    profile = '-Pazure-pilot-image,azure-pilot-portal' if portal is not None else '-Pazure-pilot-image'
    labels = [] if portal is not None else [f'-Djib.container.labels=org.opencontainers.image.revision={sha}']
    return [str(executable), "--batch-mode", "--no-transfer-progress", "--settings", str(settings),
            profile, "-DskipTests", "-Djib.console=plain", "-Djib.useOnlyProjectCache=true", *labels,
            "clean", "compile", "com.google.cloud.tools:jib-maven-plugin:3.5.2:build"]

def validate_portal_profile(repo):
    try:
        ns={'m':'http://maven.apache.org/POM/4.0.0'}
        root=ET.parse(repo/'pom.xml').getroot()
        profile=next(p for p in root.findall('m:profiles/m:profile',ns) if p.findtext('m:id',namespaces=ns)=='azure-pilot-portal')
        plugin=profile.find('m:build/m:plugins/m:plugin',ns)
        if plugin.findtext('m:artifactId',namespaces=ns)!='jib-maven-plugin' or plugin.findtext('m:version',namespaces=ns)!='3.5.2':
            raise ValueError()
        configuration=plugin.find('m:configuration',ns)
        if [node.tag.split('}')[-1] for node in configuration] != ['extraDirectories','container']:
            raise ValueError()
        paths=configuration.findall('m:extraDirectories/m:paths/m:path',ns)
        if len(paths)!=1 or [node.tag.split('}')[-1] for node in paths[0]]!=['from','into']:
            raise ValueError()
        if configuration.findtext('m:extraDirectories/m:paths/m:path/m:from',namespaces=ns)!='${env.GYMVIP_VERIFIED_PORTAL}' or configuration.findtext('m:extraDirectories/m:paths/m:path/m:into',namespaces=ns)!='/app/portal':
            raise ValueError()
        if [node.tag.split('}')[-1] for node in configuration.find('m:container',ns)]!=['environment','labels']:
            raise ValueError()
        expected={'GYMVIP_PORTAL_ENABLED':'true','GYMVIP_PORTAL_ROOT':'/app/portal'}
        if {entry.tag.split('}')[-1]:entry.text for entry in configuration.find('m:container/m:environment',ns)}!=expected:
            raise ValueError()
        labels=configuration.find('m:container/m:labels',ns)
        if len(labels)!=3 or {entry.tag.split('}')[-1]:entry.text for entry in labels}!={
            'org.opencontainers.image.revision':'${env.GYMVIP_BACKEND_SOURCE_SHA}',
            'io.gymvip.frontend.revision':'${env.GYMVIP_PORTAL_SOURCE_SHA}',
            'io.gymvip.frontend.artifact':'${env.GYMVIP_PORTAL_ARTIFACT_DIGEST}'}:
            raise ValueError()
        if configuration.find('m:from',ns) is not None or configuration.find('m:to',ns) is not None:
            raise ValueError()
    except Exception: raise SafeFailure('APPROVED_PORTAL_PROFILE_REQUIRED') from None

def registry_request(path, method="GET", bearer=None, form=None, body=None):
    if not path.startswith(("/oauth2/", "/v2/", "/acr/v1/")) or ".." in path:
        raise SafeFailure("REGISTRY_PATH_REJECTED")
    headers = {"Accept": "application/json"}
    data = None
    if bearer: headers["Authorization"] = "Bearer " + bearer
    if form is not None:
        data = urllib.parse.urlencode(form).encode("utf-8")
        headers["Content-Type"] = "application/x-www-form-urlencoded"
    elif body is not None:
        data = json.dumps(body).encode("utf-8"); headers["Content-Type"] = "application/json"
    request = urllib.request.Request("https://" + REGISTRY_HOST + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.build_opener(NoRedirect).open(request, timeout=30) as response:
            raw = response.read(1_000_001)
            if len(raw) > 1_000_000: raise SafeFailure("REGISTRY_RESPONSE_REJECTED")
            return response.status, dict(response.headers), json.loads(raw) if raw else {}
    except urllib.error.HTTPError as failure:
        # Authentication/authorization failures never count as absence.
        return failure.code, {}, {}
    except SafeFailure: raise
    except Exception:
        raise SafeFailure("REGISTRY_REQUEST_FAILED") from None

def require_absent_tag(service, sha, bearer):
    status, _, _ = registry_request(f"/v2/{SERVICES[service][0]}/manifests/{sha}", "HEAD", bearer)
    if status == 404: return
    if status == 200: raise SafeFailure("SHA_TAG_EXISTS_REFUSING_OVERWRITE")
    raise SafeFailure("TAG_ABSENCE_NOT_VERIFIED")

def acr_tokens(repo, service):
    aad = command_json(["az", "account", "get-access-token", "--subscription", SUBSCRIPTION,
                        "--resource", "https://containerregistry.azure.net", "-o", "json"], repo, "AAD_TOKEN_UNAVAILABLE")
    if not isinstance(aad, dict) or not aad.get("accessToken") or not re.fullmatch(r"[a-fA-F0-9-]{36}", aad.get("tenant", "")):
        raise SafeFailure("AAD_TOKEN_RESPONSE_REJECTED")
    status, _, receipt = registry_request("/oauth2/exchange", "POST", form={"grant_type": "access_token",
        "service": REGISTRY_HOST, "tenant": aad["tenant"], "access_token": aad["accessToken"]})
    if status != 200 or not isinstance(receipt.get("refresh_token"), str) or not receipt["refresh_token"]:
        raise SafeFailure("ACR_TOKEN_EXCHANGE_FAILED")
    refresh = receipt["refresh_token"]
    status, _, access = registry_request("/oauth2/token", "POST", form={"grant_type": "refresh_token",
        "service": REGISTRY_HOST, "scope": f"repository:{SERVICES[service][0]}:pull,push,metadata_read,metadata_write", "refresh_token": refresh})
    if status != 200 or not isinstance(access.get("access_token"), str) or not access["access_token"]:
        raise SafeFailure("ACR_REPOSITORY_TOKEN_FAILED")
    return refresh, access["access_token"]

def validate_profile(repo):
    try:
        ns = {"m": "http://maven.apache.org/POM/4.0.0"}
        root = ET.parse(repo / "pom.xml").getroot()
        profile = next(p for p in root.findall("m:profiles/m:profile", ns) if p.findtext("m:id", namespaces=ns) == "azure-pilot-image")
        if profile.findtext('m:build/m:directory',namespaces=ns) != '${project.basedir}/target/pilot-image-build':
            raise SafeFailure('ISOLATED_IMAGE_BUILD_REQUIRED')
        image_directory(repo)
        plugin = next(p for p in profile.findall("m:build/m:plugins/m:plugin", ns) if p.findtext("m:artifactId", namespaces=ns) == "jib-maven-plugin")
        if (plugin.findtext("m:version", namespaces=ns) != "3.5.2"
            or plugin.findtext("m:configuration/m:to/m:image", namespaces=ns) != "${env.GYMVIP_PILOT_IMAGE}"
            or plugin.findtext("m:configuration/m:to/m:auth/m:password", namespaces=ns) != "${env.GYMVIP_ACR_ACCESS_TOKEN}"
            or not re.fullmatch(r"eclipse-temurin:21-jre-alpine@sha256:[a-f0-9]{64}", plugin.findtext("m:configuration/m:from/m:image", namespaces=ns) or "")):
            raise SafeFailure("APPROVED_JIB_PROFILE_REQUIRED")
    except Exception:
        raise SafeFailure("APPROVED_JIB_PROFILE_REQUIRED") from None

def image_directory(repo):
    expected=repo.resolve()/'target'/'pilot-image-build'
    for candidate in (repo/'target',repo/'target'/'pilot-image-build'):
        if candidate.is_symlink() or (hasattr(candidate,'is_junction') and candidate.is_junction()):
            raise SafeFailure('IMAGE_BUILD_LINK_REJECTED')
    if expected != (repo/'target'/'pilot-image-build').resolve():
        raise SafeFailure('IMAGE_BUILD_OUTSIDE_REPOSITORY')
    return expected

def source_gate(repo, service, sha):
    if not SHA.fullmatch(sha): raise SafeFailure("FULL_SOURCE_SHA_REQUIRED")
    if capture(["git", "rev-parse", "HEAD"], repo, "GIT_HEAD_UNAVAILABLE").strip() != sha:
        raise SafeFailure("HEAD_DOES_NOT_MATCH_APPROVED_SOURCE")
    status = capture(["git", "status", "--porcelain=v1", "-z", "--untracked-files=all"], repo, "GIT_STATUS_UNAVAILABLE")
    ignored = capture(["git", "ls-files", "-z", "--others", "--ignored", "--exclude-standard", "--", "src/main", ".mvn"], repo, "BUILD_INPUT_CHECK_FAILED")
    validate_worktree(status, ignored)
    validate_profile(repo)
    github = SERVICES[service][1]
    compare = command_json(["gh", "api", f"repos/{github}/compare/{sha}...develop"], repo, "DEVELOP_ANCESTRY_NOT_VERIFIED")
    if compare.get("status") not in ("ahead", "identical") or compare.get("merge_base_commit", {}).get("sha") != sha:
        raise SafeFailure("SOURCE_NOT_INCLUDED_IN_DEVELOP")
    # The server SHA filter can return an empty set for an independently visible
    # run. Inspect the bounded recent page, then enforce the exact SHA and newest
    # matching outcome locally; never substitute another commit's successful CI.
    runs = command_json(["gh", "api", f"repos/{github}/actions/workflows/ci.yml/runs?per_page=100"], repo, "CI_NOT_VERIFIED")
    ci = approved_ci(runs.get("workflow_runs", []), sha)
    variables = command_json(["gh", "api", f"repos/{github}/actions/variables?per_page=100"], repo, "WORKFLOW_GATE_NOT_VERIFIED")
    values = {entry["name"]: entry.get("value", "") for entry in variables.get("variables", [])}
    return ci, prefer_workflow(service, values)

def publish(repo, service, sha, refresh, access, executable, portal=None):
    if os.environ.get("GYMVIP_PILOT_PUBLISH_APPROVED") != "EXCLUSIVE_EXISTING_ACR_ONLY":
        raise SafeFailure("EXPLICIT_EXCLUSIVE_PUBLICATION_APPROVAL_REQUIRED")
    # Local O_EXCL lock prevents two copies of this operator sharing the checkout.
    operator_directory = Path(__file__).resolve().parent
    lock = operator_directory / ("pilot-image-" + service + ".lock")
    try: descriptor = os.open(lock, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    except FileExistsError: raise SafeFailure("LOCAL_PUBLISH_ALREADY_RESERVED") from None
    os.close(descriptor)
    try:
        require_absent_tag(service, sha, access)
        bundle_context = prepared_bundle(repo,portal) if portal is not None else nullcontext(None)
        with bundle_context as bundle, tempfile.TemporaryDirectory(prefix="pilot-maven-", dir=operator_directory) as temporary:
            settings = Path(temporary) / "settings.xml"
            settings.write_text(maven_settings(), encoding="utf-8")
            child = maven_environment(os.environ, refresh, service, sha, bundle)
            try:
                capture(maven_command(executable, settings, sha, bundle), repo, "BUILD_OR_PUBLICATION_FAILED_CHECK_EXISTING_TAG", env=child, timeout=1800)
            finally:
                child.pop("GYMVIP_ACR_TOKEN", None); child.pop("GYMVIP_ACR_ACCESS_TOKEN", None)
        digest = (image_directory(repo) / "jib-image.digest").read_text(encoding="utf-8").strip()
        if not DIGEST.fullmatch(digest): raise SafeFailure("PUBLISHED_DIGEST_NOT_VERIFIED")
        # Lock only the tag just published; never unlock or modify an existing tag.
        path = f"/acr/v1/{SERVICES[service][0]}/_tags/{sha}?api-version=2021-07-01"
        status, _, current = registry_request(path, "GET", access)
        if status != 200 or current.get("tag", {}).get("digest") != digest:
            raise SafeFailure("PUBLISHED_DIGEST_NOT_VERIFIED")
        status, _, locked = registry_request(path, "PATCH", access, body={"writeEnabled": False, "deleteEnabled": False})
        tag = locked.get("tag", {})
        if status != 200 or tag.get("digest") != digest or tag.get("changeableAttributes", {}).get("writeEnabled") is not False or tag.get("changeableAttributes", {}).get("deleteEnabled") is not False:
            raise SafeFailure("IMAGE_PUBLISHED_LOCK_NOT_VERIFIED")
        return digest
    finally:
        lock.unlink(missing_ok=True)

def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--service", choices=tuple(SERVICES), required=True)
    parser.add_argument("--source-sha", required=True)
    parser.add_argument("--portal-source-sha", help="Optional frontend CI artifact, core only; never accepts a local dist")
    parser.add_argument("--publish", action="store_true", help="Requires separate exclusive publication approval; never deploys")
    args = parser.parse_args(argv)
    try:
        if args.portal_source_sha and args.service!='core': raise SafeFailure('PORTAL_CORE_ONLY')
        workspace = Path(__file__).resolve().parents[3]
        repo = workspace / SERVICES[args.service][0]
        ci, workflow = source_gate(repo, args.service, args.source_sha)
        report = {"service": args.service, "sourceSha": args.source_sha, "ciRun": ci,
                  "image": f"{REGISTRY_HOST}/{SERVICES[args.service][0]}:{args.source_sha}",
                  "preferredOidcWorkflow": workflow, "published": False, "deployed": False}
        portal=None
        if args.portal_source_sha:
            if workflow: raise SafeFailure('PORTAL_OIDC_WORKFLOW_NOT_SUPPORTED')
            validate_portal_profile(repo)
            portal=get_approved_artifact(args.portal_source_sha,
                lambda path:command_json(['gh','api',path],repo,'PORTAL_GITHUB_READ_FAILED'),approved_ci)
            report['portal']=portal
        if workflow:
            report["workflow"] = "azure-pilot-images.yml"
            print(json.dumps(report, sort_keys=True)); return 0
        registry = command_json(["az", "acr", "show", "--name", REGISTRY, "--resource-group", "rg-gymvip", "--subscription", SUBSCRIPTION, "-o", "json"], repo, "EXISTING_REGISTRY_NOT_FOUND")
        validate_registry(registry)
        refresh, access = acr_tokens(repo, args.service)
        require_absent_tag(args.service, args.source_sha, access)
        if args.publish:
            executable = shutil.which("mvn")
            if not executable: raise SafeFailure("NATIVE_MAVEN_REQUIRED")
            version = capture([executable, "--version"], repo, "TOOLCHAIN_NOT_VERIFIED", env=maven_environment(os.environ, "", args.service, args.source_sha))
            if "Apache Maven 3.9.10" not in version or not re.search(r"Java version: 21(?:[., ]|$)", version):
                raise SafeFailure("MAVEN_3_9_10_AND_JAVA_21_REQUIRED")
            digest = publish(repo, args.service, args.source_sha, refresh, access, executable, portal)
            report.update({"published": True, "tagLocked": True, "digest": digest,
                           "image": f"{REGISTRY_HOST}/{SERVICES[args.service][0]}@{digest}"})
        print(json.dumps(report, sort_keys=True)); return 0
    except (SafeFailure,PortalArtifactError) as failure:
        print(json.dumps({"state": "BLOCKED", "code": str(failure)})); return 2
    except Exception:
        print(json.dumps({"state": "BLOCKED", "code": "UNEXPECTED_OPERATOR_ERROR_CHECK_REGISTRY_BEFORE_RETRY"})); return 2

if __name__ == "__main__": sys.exit(main())
