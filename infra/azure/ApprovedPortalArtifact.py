"""Verify a portal from the official frontend CI, then stage only its public bytes.

No provisioning, deployment, credentials on disk, shell strings or extractall.
The archive's immutable GitHub digest and per-file hashes are independent gates.
"""
from contextlib import contextmanager
import hashlib
import json
from pathlib import Path
import re
import shutil
import stat
import subprocess
import tempfile
import threading
import zipfile

REPOSITORY = 'gymvip-upeu/gymvip-frontend'
SHA = re.compile(r'[a-f0-9]{40}')
DIGEST = re.compile(r'sha256:[a-f0-9]{64}')
HASH = re.compile(r'[a-f0-9]{64}')
ASSET = re.compile(r'assets/[a-zA-Z0-9_+-]+-[a-zA-Z0-9_-]{8,}\.(?:js|css|jpg|jpeg|png|webp|svg|ico|woff|woff2)')
ROOT_FILES = {'index.html','gymvip-logo.jpg','staticwebapp.config.json'}
HEADER_NAMES = {'Cache-Control','X-Content-Type-Options','X-Frame-Options','Referrer-Policy','Permissions-Policy','Content-Security-Policy'}

class PortalArtifactError(Exception):
    """Only fixed, non-sensitive codes cross the operator boundary."""

def require(condition, code='PORTAL_ARTIFACT_REJECTED'):
    if not condition: raise PortalArtifactError(code)

def get_approved_artifact(sha, query, select_ci):
    require(isinstance(sha,str) and SHA.fullmatch(sha), 'PORTAL_FULL_SHA_REQUIRED')
    try:
        compare = query(f'repos/{REPOSITORY}/compare/{sha}...develop')
        require(compare.get('status') in ('ahead','identical') and compare.get('merge_base_commit',{}).get('sha') == sha,
                'PORTAL_SOURCE_NOT_IN_DEVELOP')
        runs = query(f'repos/{REPOSITORY}/actions/workflows/ci.yml/runs?per_page=100')
        ci = select_ci(runs.get('workflow_runs',[]),sha)
        require(type(ci) is int and ci > 0)
        values = query(f'repos/{REPOSITORY}/actions/runs/{ci}/artifacts?per_page=100')
        matches = [item for item in values.get('artifacts',[]) if item.get('name') == 'azure-portal-'+sha]
        require(len(matches) == 1, 'PORTAL_UNIQUE_ARTIFACT_REQUIRED')
        artifact = matches[0]
        require(artifact.get('expired') is False and type(artifact.get('id')) is int and artifact['id'] > 0)
        require(artifact.get('workflow_run',{}).get('head_sha') == sha and artifact['workflow_run'].get('id') == ci)
        require(isinstance(artifact.get('digest'),str) and DIGEST.fullmatch(artifact['digest']))
        require(type(artifact.get('size_in_bytes')) is int and 0 < artifact['size_in_bytes'] <= 60_000_000)
        return {'sourceSha':sha,'ciRun':ci,'artifactId':artifact['id'],'artifactDigest':artifact['digest'],
                'archiveBytes':artifact['size_in_bytes'],'artifactName':artifact['name']}
    except PortalArtifactError: raise
    except Exception: raise PortalArtifactError('PORTAL_PROVENANCE_NOT_VERIFIED') from None

def unique_object(pairs):
    result = {}
    for key,value in pairs:
        require(key not in result)
        result[key] = value
    return result

def manifest_inventory(manifest, sha):
    require(isinstance(manifest,dict) and set(manifest) == {'schemaVersion','sourceSha','sourceTreeClean','apiBaseUrl',
        'routes','headers','assetCacheControl','files'})
    require(type(manifest['schemaVersion']) is int and manifest['schemaVersion'] == 1)
    require(manifest['sourceSha'] == sha and manifest['sourceTreeClean'] is True and manifest['apiBaseUrl'] == '')
    require(manifest['assetCacheControl'] == 'public, max-age=31536000, immutable')
    routes = manifest['routes']
    require(isinstance(routes,list) and 4 <= len(routes) <= 256 and all(isinstance(p,str) for p in routes))
    require(len(routes) == len(set(routes)) and {'/','/login','/activar-cuenta','/restablecer-contrasena'} <= set(routes))
    for path in routes:
        require(re.fullmatch(r'/(?:[a-z0-9-]+(?:/[a-z0-9-]+)*)?',path)
                and not re.match(r'/(?:api|health|actuator|assets|system|error)(?:/|$)',path))
    headers = manifest['headers']
    require(isinstance(headers,dict) and set(headers) == HEADER_NAMES)
    require(all(isinstance(v,str) and v.strip() and len(v)<=8000 and '\r' not in v and '\n' not in v for v in headers.values()))
    require(headers['Cache-Control']=='no-store' and headers['X-Content-Type-Options']=='nosniff'
            and headers['X-Frame-Options']=='DENY' and "frame-ancestors 'none'" in headers['Content-Security-Policy'])
    files = manifest['files']; inventory = {}; total = 0
    require(isinstance(files,list) and 1 <= len(files) <= 5000)
    for item in files:
        require(isinstance(item,dict) and set(item)=={'path','sha256','sizeBytes'})
        path = item['path']; size = item['sizeBytes']; checksum = item['sha256']
        require(isinstance(path,str) and (path in ROOT_FILES or ASSET.fullmatch(path)))
        require(type(size) is int and 0 < size <= 20_000_000 and isinstance(checksum,str) and HASH.fullmatch(checksum))
        require('dist/'+path not in inventory)
        inventory['dist/'+path] = item; total += size
        require(total <= 50_000_000)
    require('dist/index.html' in inventory)
    return inventory

def inspect_archive(path, sha, digest):
    try:
        require(isinstance(sha,str) and SHA.fullmatch(sha) and isinstance(digest,str) and DIGEST.fullmatch(digest))
        require(not path.is_symlink() and path.is_file() and 0 < path.stat().st_size <= 60_000_000)
        hasher = hashlib.sha256()
        with path.open('rb') as stream:
            for chunk in iter(lambda:stream.read(65_536),b''): hasher.update(chunk)
        require('sha256:'+hasher.hexdigest()==digest,'PORTAL_ARCHIVE_DIGEST_MISMATCH')
        with zipfile.ZipFile(path) as archive:
            infos = archive.infolist(); names = [item.filename for item in infos]
            require(len(infos)<=5003 and len(set(names))==len(names))
            total = 0; members = {}
            for info in infos:
                kind = stat.S_IFMT(info.external_attr >> 16)
                require(kind in (0,stat.S_IFREG,stat.S_IFDIR) and not info.flag_bits & 1)
                if info.is_dir():
                    require(info.filename in ('dist/','dist/assets/')); continue
                require(kind != stat.S_IFDIR and 0 < info.file_size <= 20_000_000)
                total += info.file_size; require(total <= 51_000_000)
                members[info.filename] = info
            require('portal-manifest.json' in members and members['portal-manifest.json'].file_size <= 1_000_000)
            raw = archive.read(members['portal-manifest.json'])
            manifest = json.loads(raw.decode('utf-8'),object_pairs_hook=unique_object)
            inventory = manifest_inventory(manifest,sha)
            require(set(members)==set(inventory)|{'portal-manifest.json'})
            files = {'portal-manifest.json':raw}
            for name,item in inventory.items():
                require(members[name].file_size == item['sizeBytes'])
                with archive.open(members[name]) as stream: data = stream.read(item['sizeBytes']+1)
                require(len(data)==item['sizeBytes'] and hashlib.sha256(data).hexdigest()==item['sha256'])
                files[name] = data
            return {'manifest':manifest,'files':files}
    except PortalArtifactError: raise
    except Exception: raise PortalArtifactError('PORTAL_ARCHIVE_REJECTED') from None

def download_artifact(receipt, path):
    """Bounded streaming through authenticated gh; never prints redirected URLs or provider output."""
    executable = shutil.which('gh'); require(executable, 'PORTAL_GH_REQUIRED')
    command = [executable,'api',f"repos/{REPOSITORY}/actions/artifacts/{receipt['artifactId']}/zip"]
    process = subprocess.Popen(command,stdin=subprocess.DEVNULL,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL)
    expired = threading.Event()
    def stop():
        expired.set()
        try: process.kill()
        except OSError: pass
    timer = threading.Timer(120,stop); timer.daemon=True; timer.start()
    try:
        total=0
        with path.open('xb') as output:
            for chunk in iter(lambda:process.stdout.read(65_536),b''):
                total+=len(chunk); require(total<=60_000_000,'PORTAL_DOWNLOAD_TOO_LARGE'); output.write(chunk)
        require(process.wait(timeout=10)==0 and not expired.is_set(),'PORTAL_DOWNLOAD_FAILED')
    finally:
        timer.cancel()
        if process.poll() is None: process.kill()
        process.wait(timeout=10)
        process.stdout.close()

@contextmanager
def prepared_bundle(repo, receipt, downloader=download_artifact):
    """Stage under this repository's target, outside the isolated Maven clean directory."""
    target = repo.resolve()/'target'
    require(not target.is_symlink() and not (hasattr(target,'is_junction') and target.is_junction()),'PORTAL_TARGET_LINK_REJECTED')
    target.mkdir(exist_ok=True)
    require(target.resolve()==target,'PORTAL_TARGET_OUTSIDE_REPOSITORY')
    with tempfile.TemporaryDirectory(prefix='pilot-portal-',dir=target) as temporary:
        staging = Path(temporary).resolve()
        require(staging.parent==target,'PORTAL_STAGE_OUTSIDE_REPOSITORY')
        archive = staging/'source.zip'; downloader(receipt,archive)
        verified = inspect_archive(archive,receipt['sourceSha'],receipt['artifactDigest'])
        bundle = staging/'bundle'; bundle.mkdir()
        for name,data in verified['files'].items():
            destination = bundle/name
            require(destination.resolve().is_relative_to(bundle))
            destination.parent.mkdir(parents=True,exist_ok=True)
            with destination.open('xb') as output: output.write(data)
        yield {**receipt,'directory':bundle}
