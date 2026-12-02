"""Configure only Orders SANDBOX on the existing core pilot. Default is read-only.

--apply stores/reuses an identical versioned Key Vault map and secret-scope role;
--bind additionally requires GYMVIP_ORDERS_SANDBOX_APPROVED=EXISTING_PILOT_TEST_ONLY.
No Orders POST, charges, notifications, provisioning, images or database changes.
Run only in an exclusive pilot configuration window. Bind normally requires ETag.
Only --exclusive-window AND GYMVIP_ORDERS_EXCLUSIVE_WINDOW=ONE_ACTIVE_OPERATOR
allow two genuinely absent ETags after an unchanged snapshot check. This is an
operational single-writer exception, NOT atomic CAS. Empty/malformed/conflicting
ETags never qualify. Identical bindings do not create another revision.
JSON Merge Patch contract:
https://learn.microsoft.com/en-us/rest/api/resource-manager/containerapps/container-apps/update?view=rest-resource-manager-containerapps-2024-03-01 Credentials stay in memory
and TLS bodies, never command arguments, source files or reports. Optional SDKs
load only in main; offline unit tests need only Python's standard library.
"""
import argparse
import base64
import copy
import hmac
import json
import os
from pathlib import Path
import re
import sys
import time
import uuid

SUBSCRIPTION='061cddc6-f259-4a36-a20d-fc0cbda8d8c8'
ARM='https://management.azure.com'
GROUP=f'/subscriptions/{SUBSCRIPTION}/resourceGroups/rg-gymvip'
APP_ID=GROUP+'/providers/Microsoft.App/containerApps/gymvip-api-pilot'
APP_URL=ARM+APP_ID+'?api-version=2024-03-01'
IDENTITY=GROUP+'/providers/Microsoft.ManagedIdentity/userAssignedIdentities/id-gymvip-pilot'
ENVIRONMENT=GROUP+'/providers/Microsoft.App/managedEnvironments/env-gymvip'
ORG='11111111-1111-4111-8111-111111111111'
VAULT='https://kv-gymvip-061cddc.vault.azure.net'
SECRET_NAME='pilot-mercadopago-orders-sandbox'
SECRET_URL=VAULT+'/secrets/'+SECRET_NAME
SLOT='provider-mercadopago-orders-sandbox'
SECRET_SCOPE=GROUP+'/providers/Microsoft.KeyVault/vaults/kv-gymvip-061cddc/secrets/'+SECRET_NAME
ROLE=f'/subscriptions/{SUBSCRIPTION}/providers/Microsoft.Authorization/roleDefinitions/4633458b-17de-408a-b874-0445c86b69e6'
RETURN_URL='https://gymvip.vercel.app/pagos/retorno'
API_URL='https://gymvip-api-pilot.salmonwave-b60d55e2.westus.azurecontainerapps.io'
MERCHANT_URL='https://api.mercadolibre.com/users/me'
MAP_NAME='MERCADOPAGO_SANDBOX_CREDENTIALS_BASE64'
CONFIG={'MERCADOPAGO_SANDBOX_ENABLED':'true','MERCADOPAGO_RETURN_URL':RETURN_URL,'MERCADOPAGO_WEBHOOK_BASE_URL':API_URL}
ROOT=Path(__file__).resolve().parents[2]
REPORT=ROOT/'target/v6-orders-pilot-config.json'

class SafeFailure(Exception):pass

def parse_env(text):
    if len(text)>1_000_000:raise SafeFailure('ENV_TOO_LARGE')
    result={}
    for line in text.splitlines():
        if not line.strip() or line.lstrip().startswith('#'):continue
        match=re.fullmatch(r'\s*(?:export\s+)?([A-Za-z_][A-Za-z0-9_]*)\s*=(.*)',line)
        if not match:raise SafeFailure('ENV_FORMAT_INVALID')
        name,value=match.group(1),match.group(2).strip()
        if name in result:raise SafeFailure('ENV_DUPLICATE_KEY')
        if value.startswith(('"',"'")):
            if len(value)<2 or value[-1]!=value[0]:raise SafeFailure('ENV_QUOTE_INVALID')
            value=value[1:-1]
        if len(value)>32768 or any(c in value for c in '\r\n\x00'):raise SafeFailure('ENV_VALUE_INVALID')
        result[name]=value
    return result

def check_existing_map(existing,expected):
    try:
        def canonical(encoded):
            if not isinstance(encoded,str) or len(encoded)>65536:raise ValueError()
            decoded=json.loads(base64.b64decode(encoded,validate=True))
            if not isinstance(decoded,dict):raise ValueError()
            return json.dumps(decoded,sort_keys=True,separators=(',',':')).encode()
        if not hmac.compare_digest(canonical(existing),canonical(expected)):raise ValueError()
    except Exception:raise SafeFailure('EXISTING_MAP_REQUIRES_REVIEW') from None

def credential_map(values):
    token=values.get('MERCADOPAGO_ACCESS_TOKEN','')
    collector=values.get('MERCADOPAGO_COLLECTOR_ID','')
    secret=values.get('MERCADOPAGO_WEBHOOK_SECRET','')
    if not isinstance(token,str) or not 16<=len(token)<=512 or not re.fullmatch(r'(?:TEST-|APP_USR-)[A-Za-z0-9_-]+',token):raise SafeFailure('TOKEN_FORMAT_INVALID')
    if not isinstance(collector,str) or not re.fullmatch(r'[1-9][0-9]{0,19}',collector):raise SafeFailure('COLLECTOR_FORMAT_INVALID')
    if not isinstance(secret,str) or not re.fullmatch(r'[A-Za-z0-9_-]{16,255}',secret):raise SafeFailure('WEBHOOK_SECRET_FORMAT_INVALID')
    encoded=base64.b64encode(json.dumps({ORG:{'accessToken':token,'collectorId':collector,'webhookSecret':secret}},sort_keys=True,separators=(',',':')).encode()).decode()
    existing=values.get(MAP_NAME,'')
    if existing:check_existing_map(existing,encoded)
    return encoded

def environment_values(app):
    try:
        entries=app['properties']['template']['containers'][0].get('env',[])
        names=[e['name'] for e in entries]
        if len(names)!=len(set(names)):raise ValueError()
        return {entry['name']:{key:value for key,value in entry.items() if value is not None} for entry in entries}
    except Exception:raise SafeFailure('APP_ENV_REQUIRES_REVIEW') from None

def identity_key(app):
    try:
        keys=list(app['identity']['userAssignedIdentities'])
        if len(keys)!=1 or keys[0].casefold()!=IDENTITY.casefold():raise ValueError()
        return keys[0]
    except Exception:raise SafeFailure('PILOT_IDENTITY_CHANGED') from None


def validate_app(app):
    try:
        props=app['properties'];template=props['template'];config=props['configuration']
        identity=app['identity'];ids=identity['userAssignedIdentities']
        key=identity_key(app)
        if (app['id'].casefold()!=APP_ID.casefold() or identity['type']!='UserAssigned'
            or props['provisioningState']!='Succeeded' or not props.get('latestRevisionName')
            or props['latestRevisionName']!=props.get('latestReadyRevisionName')
            or str(props.get('environmentId',props.get('managedEnvironmentId'))).casefold()!=ENVIRONMENT.casefold()
            or ('managedEnvironmentId' in props and str(props['managedEnvironmentId']).casefold()!=ENVIRONMENT.casefold())
            or template['scale'].get('minReplicas')!=0 or template['scale'].get('maxReplicas')!=1
            or len(template['containers'])!=1 or config['ingress']['external'] is not True
            or config['ingress'].get('allowInsecure',False) is not False
            or 'https://'+config['ingress']['fqdn']!=API_URL):raise ValueError()
        if not re.fullmatch(r'gymvippilot061cddc\.azurecr\.io/gymvip-backend@sha256:[a-f0-9]{64}',template['containers'][0]['image']):raise ValueError()
        principal=ids[key]['principalId']
        if str(uuid.UUID(principal))!=principal.lower():raise ValueError()
        env=environment_values(app)
        if env.get('CULQI_LIVE_ENABLED')!={'name':'CULQI_LIVE_ENABLED','value':'false'}:raise SafeFailure('CULQI_LIVE_MUST_REMAIN_FALSE')
        if env.get('CORS_ALLOWED_ORIGINS',{}).get('value')!='https://gymvip-frontend.vercel.app' or env.get('CORS_PUBLIC_ALLOWED_ORIGINS',{}).get('value')!='https://gymvip.vercel.app':raise SafeFailure('CORS_BOUNDARY_CHANGED')
        return principal
    except SafeFailure:raise
    except Exception:raise SafeFailure('PILOT_APP_BOUNDARY_CHANGED') from None

def validated_reference(reference):
    if not isinstance(reference,str) or not re.fullmatch(re.escape(SECRET_URL)+r'/[a-fA-F0-9]{32}',reference):raise SafeFailure('SECRET_REFERENCE_REQUIRES_REVIEW')
    return reference

def runtime_body(app,reference):
    validate_app(app);validated_reference(reference)
    managed_identity=identity_key(app)
    template=copy.deepcopy(app['properties']['template']);config=copy.deepcopy(app['properties']['configuration'])
    env=template['containers'][0].get('env',[])
    env=[e for e in env if e['name'] not in {MAP_NAME,*CONFIG}]
    env.append({'name':MAP_NAME,'secretRef':SLOT})
    env.extend({'name':name,'value':value} for name,value in CONFIG.items())
    template['containers'][0]['env']=env
    template['revisionSuffix']='orders-'+uuid.uuid4().hex[:12]
    existing=[s for s in config.get('secrets',[]) if s['name']==SLOT]
    if len(existing)>1:raise SafeFailure('SECRET_SLOT_DUPLICATED')
    if existing and (existing[0].get('keyVaultUrl')!=reference or str(existing[0].get('identity')).casefold()!=managed_identity.casefold()):raise SafeFailure('EXISTING_SLOT_REQUIRES_REVIEW')
    config['secrets']=[s for s in config.get('secrets',[]) if s['name']!=SLOT]+[{'name':SLOT,'keyVaultUrl':reference,'identity':managed_identity}]
    # Arrays must be complete; unrelated scalar/object fields are intentionally omitted.
    return {'properties':{'configuration':{'secrets':config['secrets']},
        'template':{'containers':template['containers'],'revisionSuffix':template['revisionSuffix']}}}

def validate_merchant(data,collector):
    if (not isinstance(data,dict) or str(data.get('id'))!=collector or data.get('site_id')!='MPE'
        or not isinstance(data.get('tags'),list) or 'test_user' not in data['tags']):raise SafeFailure('SANDBOX_MERCHANT_NOT_VERIFIED')
    return True

def require_etag(value):
    # If-Match '*' only tests existence; it does not protect the snapshot.
    if not isinstance(value,str) or not value or value.strip()!=value or value=='*' or len(value)>512 or any(ord(c)<32 or ord(c)==127 for c in value):
        raise SafeFailure('APP_ETAG_REQUIRED')
    return value

def exclusive_authorized(enabled,attestation):
    if enabled and attestation!='ONE_ACTIVE_OPERATOR':raise SafeFailure('EXCLUSIVE_WINDOW_ATTESTATION_REQUIRED')
    return enabled is True and attestation=='ONE_ACTIVE_OPERATOR'

def revision_headers(before,after,old_etag=None,new_etag=None,*,exclusive_window=False,exclusive_attestation=None):
    exclusive=exclusive_authorized(exclusive_window,exclusive_attestation)
    validate_app(after)
    for name in ('identity','location'):
        if before.get(name)!=after.get(name):raise SafeFailure('APP_CHANGED_BEFORE_BIND')
    for name in ('template','configuration','latestRevisionName','latestReadyRevisionName','environmentId','managedEnvironmentId'):
        if before['properties'].get(name)!=after['properties'].get(name):raise SafeFailure('APP_CHANGED_BEFORE_BIND')
    if old_etag is None and new_etag is None and exclusive:return {}
    require_etag(old_etag);require_etag(new_etag)
    if old_etag!=new_etag:raise SafeFailure('APP_CHANGED_BEFORE_BIND')
    return {'If-Match':old_etag}

def merged_runtime(app,body):
    # The allowlisted merge cannot remove or replay ingress/scale/identity/location.
    if (set(body)!={'properties'} or set(body['properties'])!={'configuration','template'}
        or set(body['properties']['configuration'])!={'secrets'}
        or set(body['properties']['template'])!={'containers','revisionSuffix'}
        or not isinstance(body['properties']['configuration']['secrets'],list)
        or not isinstance(body['properties']['template']['containers'],list)):
        raise SafeFailure('PATCH_BODY_NOT_MINIMAL')
    result=copy.deepcopy(app)
    result['properties']['configuration']['secrets']=copy.deepcopy(body['properties']['configuration']['secrets'])
    result['properties']['template']['containers']=copy.deepcopy(body['properties']['template']['containers'])
    result['properties']['template']['revisionSuffix']=body['properties']['template']['revisionSuffix']
    return result

def same_runtime_configuration(app,body):
    def normalized(properties):
        result=copy.deepcopy(properties)
        result['template'].pop('revisionSuffix',None)
        for container in result['template']['containers']:
            container['env']=sorted(({key:value for key,value in entry.items() if value is not None}
                for entry in container.get('env',[])),key=lambda entry:entry['name'])
        result['configuration']['secrets']=sorted(({key:value for key,value in entry.items() if value is not None}
            for entry in result['configuration'].get('secrets',[])),key=lambda entry:entry['name'])
        return result
    actual={name:app['properties'][name] for name in ('template','configuration')}
    expected={name:body['properties'][name] for name in ('template','configuration')}
    return app['location']==body['location'] and app['identity']==body['identity'] and normalized(actual)==normalized(expected)

def role_assignment(principal):
    try:
        if str(uuid.UUID(principal))!=principal.lower():raise ValueError()
    except Exception:raise SafeFailure('IDENTITY_PRINCIPAL_INVALID') from None
    assignment=str(uuid.uuid5(uuid.NAMESPACE_URL,SECRET_SCOPE.lower()+principal+ROLE))
    url=ARM+SECRET_SCOPE+'/providers/Microsoft.Authorization/roleAssignments/'+assignment+'?api-version=2022-04-01'
    return url,{'properties':{'roleDefinitionId':ROLE,'principalId':principal,'principalType':'ServicePrincipal'}}

def validate_flags(apply,bind,approval):
    if bind and not apply:raise SafeFailure('BIND_REQUIRES_APPLY')
    if bind and approval!='EXISTING_PILOT_TEST_ONLY':raise SafeFailure('BIND_APPROVAL_REQUIRED')

def allowed_request(method,url):
    if url==APP_URL:return method in {'GET','PATCH'}
    if re.fullmatch(re.escape(SECRET_URL)+r'(?:/[a-fA-F0-9]{32})?\?api-version=7\.4',url):
        return method=='GET' or method=='PUT' and url==SECRET_URL+'?api-version=7.4'
    prefix=ARM+SECRET_SCOPE+'/providers/Microsoft.Authorization/roleAssignments/'
    return method in {'GET','PUT'} and bool(re.fullmatch(re.escape(prefix)+r'[a-f0-9-]{36}\?api-version=2022-04-01',url))

class Client:
    def __init__(self,profile,requests,*,exclusive_window=False,exclusive_attestation=None):
        self.profile=profile;self.requests=requests
        self.exclusive=exclusive_authorized(exclusive_window,exclusive_attestation)
    def request(self,method,url,body=None,accepted=(200,),headers=None,timeout=20,exclusive_no_etag=False):
        if not allowed_request(method,url):raise SafeFailure('DESTINATION_NOT_AUTHORIZED')
        if headers and (set(headers)!={'If-Match'} or method!='PATCH' or url!=APP_URL):raise SafeFailure('HEADERS_NOT_AUTHORIZED')
        if method=='PATCH':
            # A caller must supply both constructor attestation and per-request context.
            # Presence of any If-Match value always uses strict ETag validation.
            if headers is not None and 'If-Match' in headers:require_etag(headers['If-Match'])
            elif not (self.exclusive and exclusive_no_etag is True and headers=={}):raise SafeFailure('APP_ETAG_REQUIRED')
            merged_runtime({'properties':{'configuration':{},'template':{}}},body)
        audience='https://vault.azure.net' if url.startswith(VAULT+'/') else ARM+'/'
        token=self.profile.get_raw_token(resource=audience)[0][2]['accessToken']
        try:
            response=self.requests.request(method,url,headers={'Authorization':'Bearer '+token,**(headers or {})},json=body,timeout=timeout,allow_redirects=False)
            if response.status_code not in accepted:raise SafeFailure('AZURE_OPERATION_NOT_CONFIRMED')
            return response
        except SafeFailure:raise
        except Exception:raise SafeFailure('AZURE_OPERATION_UNAVAILABLE') from None
    def public_get(self,url,bearer=None,timeout=20):
        if url not in {RETURN_URL,MERCHANT_URL,API_URL+'/api/v1/health/readiness'} or (bearer is not None and url!=MERCHANT_URL):raise SafeFailure('DESTINATION_NOT_AUTHORIZED')
        try:return self.requests.get(url,headers={'Authorization':'Bearer '+bearer} if bearer else {},timeout=timeout,allow_redirects=False)
        except Exception:raise SafeFailure('PUBLIC_CHECK_UNAVAILABLE') from None

def secret_receipt(response,expected):
    if response.status_code==404:return None
    data=response.json()
    if data.get('attributes',{}).get('enabled') is not True:raise SafeFailure('EXISTING_SECRET_DISABLED')
    check_existing_map(data.get('value'),expected)
    return validated_reference(data.get('id'))

def inspect_binding(client,app,expected):
    entry=environment_values(app).get(MAP_NAME)
    if not entry or (entry.get('value','')=='' and not entry.get('secretRef')):return
    if entry.get('value'):
        if entry.get('secretRef'):raise SafeFailure('EXISTING_BINDING_REQUIRES_REVIEW')
        check_existing_map(entry['value'],expected);return
    if entry.get('secretRef')!=SLOT:raise SafeFailure('EXISTING_BINDING_REQUIRES_REVIEW')
    slots=[s for s in app['properties']['configuration'].get('secrets',[]) if s.get('name')==SLOT]
    if len(slots)!=1 or str(slots[0].get('identity')).casefold()!=identity_key(app).casefold():raise SafeFailure('EXISTING_BINDING_REQUIRES_REVIEW')
    reference=validated_reference(slots[0].get('keyVaultUrl'))
    secret_receipt(client.request('GET',reference+'?api-version=7.4'),expected)

def wait_ready(client,before,body,reference,clock=time.monotonic,sleep=time.sleep):
    deadline=clock()+300
    wanted='gymvip-api-pilot--'+body['properties']['template']['revisionSuffix']
    while clock()<deadline:
        remaining=max(0.1,deadline-clock())
        current=client.request('GET',APP_URL,timeout=min(20,remaining)).json()
        props=current.get('properties',{})
        latest=props.get('latestRevisionName')
        if latest not in {before['properties']['latestRevisionName'],wanted}:raise SafeFailure('UNEXPECTED_RUNTIME_REVISION')
        if props.get('provisioningState')=='Failed':raise SafeFailure('RUNTIME_REVISION_FAILED')
        if latest==wanted and props.get('latestReadyRevisionName')==wanted and props.get('provisioningState')=='Succeeded':
            validate_app(current)
            # Desired content must survive ARM; no readiness claim from HTTP alone.
            if not same_runtime_configuration(current,body):raise SafeFailure('BOUND_CONFIGURATION_MISMATCH')
            if clock()>=deadline:break
            health=client.public_get(API_URL+'/api/v1/health/readiness',timeout=min(20,max(0.1,deadline-clock())))
            if health.status_code==200 and health.json().get('status')=='UP':return wanted
        remaining=deadline-clock()
        if remaining>0:sleep(min(5,remaining))
    raise SafeFailure('RUNTIME_READINESS_TIMEOUT')

def configure(client,source,apply=False,bind=False,approval=None,clock=time.monotonic,sleep=time.sleep,*,exclusive_window=False,exclusive_attestation=None):
    validate_flags(apply,bind,approval);exclusive_authorized(exclusive_window,exclusive_attestation)
    encoded=credential_map(source)
    first=client.request('GET',APP_URL);app=first.json();principal=validate_app(app)
    etag=first.headers.get('ETag',app.get('etag'))
    inspect_binding(client,app,encoded)
    reference=secret_receipt(client.request('GET',SECRET_URL+'?api-version=7.4',accepted=(200,404)),encoded)
    report={'state':'PLANNED','organizationId':ORG,'app':'gymvip-api-pilot','secretName':SECRET_NAME,
        'stored':False,'bound':False,'ready':False,'noOp':False,'merchantVerified':False,'returnVerified':False,
        'atomicCAS':False,'ifMatchRequested':False,'exclusiveNoEtag':False,'reconciledAfterTimeout':False,
        'valuesPrinted':False,'realPaymentsEnabled':False,'billableComputeCreated':0}
    if not apply:return report
    if reference is None:
        # Recheck immediately before storing; versions remain immutable. Exclusive operator window required.
        reference=secret_receipt(client.request('GET',SECRET_URL+'?api-version=7.4',accepted=(200,404)),encoded)
        if reference is None:
            result=client.request('PUT',SECRET_URL+'?api-version=7.4',{'value':encoded,'attributes':{'enabled':True},'tags':{'application':'gymvip','environment':'pilot','service':'core','purpose':'orders-sandbox'}})
            reference=secret_receipt(result,encoded)
    role_url,role_body=role_assignment(principal)
    existing=client.request('GET',role_url,accepted=(200,404))
    if existing.status_code==404:client.request('PUT',role_url,role_body,accepted=(200,201))
    else:
        actual=existing.json().get('properties',{})
        if actual.get('principalId')!=principal or actual.get('roleDefinitionId','').lower()!=ROLE.lower():raise SafeFailure('SECRET_ROLE_REQUIRES_REVIEW')
    report.update({'state':'STORED','stored':True,'secretReference':reference})
    if not bind:return report
    merchant=client.public_get(MERCHANT_URL,source['MERCADOPAGO_ACCESS_TOKEN'])
    if merchant.status_code!=200:raise SafeFailure('SANDBOX_MERCHANT_NOT_VERIFIED')
    validate_merchant(merchant.json(),source['MERCADOPAGO_COLLECTOR_ID']);report['merchantVerified']=True
    if client.public_get(RETURN_URL).status_code!=200:raise SafeFailure('RETURN_PAGE_NOT_READY')
    report['returnVerified']=True
    body=runtime_body(app,reference)
    expected=merged_runtime(app,body)
    # Permission propagation is bounded, then compare the original revision and every mutable setting.
    sleep(5)
    fresh=client.request('GET',APP_URL);current=fresh.json()
    headers=revision_headers(app,current,etag,fresh.headers.get('ETag',current.get('etag')),
        exclusive_window=exclusive_window,exclusive_attestation=exclusive_attestation)
    no_etag=not headers
    report['exclusiveNoEtag']=no_etag
    if same_runtime_configuration(current,expected):
        health=client.public_get(API_URL+'/api/v1/health/readiness')
        if health.status_code!=200 or health.json().get('status')!='UP':raise SafeFailure('RUNTIME_READINESS_NOT_CONFIRMED')
        report.update({'state':'READY','bound':True,'ready':True,'noOp':True,'revision':current['properties']['latestReadyRevisionName']})
        return report
    try:
        report['ifMatchRequested']=not no_etag
        client.request('PATCH',APP_URL,body,accepted=(200,201,202),headers=headers,exclusive_no_etag=no_etag)
    except SafeFailure as failure:
        if str(failure)!='AZURE_OPERATION_UNAVAILABLE':raise
        # Unknown write outcome: observe the requested revision. Never repeat PATCH or roll back.
        report['reconciledAfterTimeout']=True
    report['revision']=wait_ready(client,app,expected,reference,clock,sleep)
    report['bound']=True
    report.update({'state':'READY','ready':True})
    return report

def main(argv=None):
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--backend-env',type=Path,required=True)
    parser.add_argument('--apply',action='store_true');parser.add_argument('--bind',action='store_true')
    parser.add_argument('--exclusive-window',action='store_true',help='Operational single-writer attestation; no atomic CAS when both ETags are absent')
    args=parser.parse_args(argv);lock=None;result=2
    try:
        validate_flags(args.apply,args.bind,os.environ.get('GYMVIP_ORDERS_SANDBOX_APPROVED'))
        exclusive_authorized(args.exclusive_window,os.environ.get('GYMVIP_ORDERS_EXCLUSIVE_WINDOW'))
        if args.backend_env.resolve()!=ROOT/'.env':raise SafeFailure('ONLY_OFFICIAL_BACKEND_ENV_ALLOWED')
        if args.apply:
            REPORT.parent.mkdir(exist_ok=True)
            lock=REPORT.with_suffix('.lock')
            try:descriptor=os.open(lock,os.O_CREAT|os.O_EXCL|os.O_WRONLY,0o600)
            except FileExistsError:lock=None;raise SafeFailure('LOCAL_OPERATOR_ALREADY_RUNNING') from None
            os.close(descriptor)
        source=parse_env(args.backend_env.read_text(encoding='utf-8-sig'))
        from azure.cli.core import get_default_cli
        from azure.cli.core._profile import Profile
        import requests
        profile=Profile(cli_ctx=get_default_cli())
        if profile.get_subscription()['id']!=SUBSCRIPTION:raise SafeFailure('SUBSCRIPTION_NOT_PILOT')
        context={'exclusive_window':args.exclusive_window,'exclusive_attestation':os.environ.get('GYMVIP_ORDERS_EXCLUSIVE_WINDOW')}
        report=configure(Client(profile,requests,**context),source,args.apply,args.bind,os.environ.get('GYMVIP_ORDERS_SANDBOX_APPROVED'),**context)
        result=0
    except SafeFailure as error:report={'state':'BLOCKED','code':str(error),'valuesPrinted':False,'ready':False,'mayHaveStored':args.apply,'mayHaveBound':args.bind}
    except Exception:report={'state':'BLOCKED','code':'PRIVATE_OPERATOR_FAILURE','valuesPrinted':False,'ready':False,'mayHaveStored':args.apply,'mayHaveBound':args.bind}
    finally:
        if lock is not None:lock.unlink(missing_ok=True)
    REPORT.parent.mkdir(exist_ok=True);REPORT.write_text(json.dumps(report,sort_keys=True,indent=2),encoding='utf-8')
    print(json.dumps(report,sort_keys=True));return result

if __name__=='__main__':sys.exit(main())
