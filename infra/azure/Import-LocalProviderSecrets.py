"""Inventory every supplied variable; import only missing, reviewed provider secrets.

Default is read-only. --apply stores secrets and --bind additionally creates a new
revision of the TWO EXISTING apps. Never replaces DB/JWT/service credentials,
bootstrap passwords, ports, CORS, modes, images, ingress, scale or source files.
Values exist only in private process memory and TLS request bodies, never argv or
reports. SDK dependencies are loaded only for the operator, not offline tests.
"""
import argparse
import copy
import json
from pathlib import Path
import re
import sys
import time
from urllib.parse import urlparse
import uuid

SUBSCRIPTION='061cddc6-f259-4a36-a20d-fc0cbda8d8c8'
ARM='https://management.azure.com'
GROUP=f'/subscriptions/{SUBSCRIPTION}/resourceGroups/rg-gymvip'
VAULT='https://kv-gymvip-061cddc.vault.azure.net'
APPS={'core':'gymvip-api-pilot','comms':'gymvip-comms-pilot'}
SECRETS={'core':{'APIPERUDEV_TOKEN':'pilot-apiperudev-token','MERCADOPAGO_ACCESS_TOKEN':'pilot-mercadopago-test-token'},'comms':{
    'RESEND_API_KEY':'pilot-resend-key','WHATSAPP_ACCESS_TOKEN':'pilot-whatsapp-token',
    'WHATSAPP_APP_SECRET':'pilot-whatsapp-app-secret','WHATSAPP_WEBHOOK_VERIFY_TOKEN':'pilot-whatsapp-webhook-token'}}
CONFIG={'core':{'APIPERUDEV_BASE_URL','APIPERUDEV_ENABLED','SENTRY_DSN','SENTRY_ENVIRONMENT'},
        'comms':{'EMAIL_FROM','WHATSAPP_PHONE_ID','WHATSAPP_WABA_ID','WHATSAPP_API_VERSION'}}
PRESERVE={'DB_JDBC_URL','DB_USERNAME','DB_PASSWORD','JWT_SECRET','APP_COMMS_TOKEN','APP_COMMS_URL',
    'COMMS_DB_URL','COMMS_DB_USERNAME','COMMS_DB_PASSWORD','COMMS_SERVICE_TOKEN','PORT',
    'CORS_ALLOWED_ORIGINS','CORS_PUBLIC_ALLOWED_ORIGINS','COMMS_MODE','EMAIL_MODE','EMAIL_PROVIDER',
    'SPRING_PROFILES_ACTIVE','FIREBASE_SERVICE_ACCOUNT_BASE64','FIREBASE_PROJECT_ID'}

class SafeFailure(Exception):pass

def parse_env(text,quarantine=False,quarantined=None):
    if len(text)>1_000_000:raise SafeFailure('ENV_TOO_LARGE')
    result={}
    for number,line in enumerate(text.splitlines(),1):
        if not line.strip() or line.lstrip().startswith('#'):continue
        match=re.fullmatch(r'\s*(?:export\s+)?([A-Za-z_][A-Za-z0-9_]*)\s*=(.*)',line)
        if not match:
            if quarantine and '=' in line:
                if quarantined is not None:quarantined.append(number)
                continue
            raise SafeFailure('ENV_FORMAT_INVALID')
        name,value=match.group(1),match.group(2).strip()
        if name in result:raise SafeFailure('ENV_DUPLICATE_KEY')
        if value.startswith(('"',"'")):
            if len(value)<2 or value[-1]!=value[0]:raise SafeFailure('ENV_QUOTE_INVALID')
            value=value[1:-1]
        if len(value)>32768 or any(c in value for c in '\r\n\x00'):raise SafeFailure('ENV_VALUE_INVALID')
        result[name]=value
    return result

def usable(value):
    return bool(value and len(value.strip())>=8 and not re.match(r'(?i)^(?:change[_-]?me|your[-_]|replace|\$\{)',value.strip()))

def build_plan(sources,existing):
    rows=[]
    for service,values in sources.items():
        if service not in SECRETS:raise SafeFailure('SERVICE_INVALID')
        for name,value in sorted(values.items()):
            private=bool(re.search(r'TOKEN|PASSWORD|SECRET|API_KEY|ACCOUNT_BASE64',name))
            secret=SECRETS[service].get(name)
            if name.startswith('FIREBASE_SERVICFIREBASE_'):action='INVALID_VARIABLE_NAME'
            elif name in PRESERVE or name.endswith('_INITIAL_PASSWORD'):action='PRESERVE_AZURE'
            elif name.startswith('TEST_'):action='DEVELOPMENT_ONLY'
            elif secret:action='SOURCE_NOT_USABLE' if not usable(value) else 'KEEP_EXISTING_SECRET' if secret in existing else 'IMPORT_MISSING_SECRET'
            elif name in CONFIG[service]:action='REVIEW_PROVIDER_CONFIG'
            else:action='REVIEW_UNUSED_OR_OPERATIONAL_CONFIG'
            rows.append({'service':service,'name':name,'classification':'PRIVATE_SECRET' if private else 'CONFIGURATION',
                         'sourcePresent':bool(value),'action':action,**({'secretName':secret} if secret else {})})
    return rows

def provider_url(value):
    parsed=urlparse(value)
    if (parsed.scheme!='https' or parsed.hostname not in {'api.apiperu.dev','apiperu.dev'} or parsed.username or parsed.password
        or parsed.port not in (None,443) or parsed.query or parsed.fragment or parsed.path.rstrip('/') not in ('','/api')):
        raise SafeFailure('APIPERUDEV_URL_NOT_AUTHORIZED')
    return value.rstrip('/')

def runtime_body(app,service,refs,identity,config):
    if service not in SECRETS or set(refs)-set(SECRETS[service]) or set(config)-CONFIG[service]:raise SafeFailure('RUNTIME_VARIABLE_NOT_AUTHORIZED')
    template=copy.deepcopy(app['properties']['template'])
    if template['scale'].get('minReplicas')!=0 or template['scale'].get('maxReplicas')!=1 or len(template['containers'])!=1:raise SafeFailure('PILOT_BOUNDARY_CHANGED')
    if not template['containers'][0]['image'].startswith('gymvippilot061cddc.azurecr.io/gymvip-'):raise SafeFailure('IMAGE_NOT_PILOT')
    secrets=copy.deepcopy(app['properties']['configuration'].get('secrets',[]))
    env=template['containers'][0].get('env',[])
    for name,uri in refs.items():
        prefix=VAULT+'/secrets/'+SECRETS[service][name]
        if uri!=prefix and not uri.startswith(prefix+'/'):raise SafeFailure('SECRET_REFERENCE_NOT_PILOT')
        if any(e['name']==name and (e.get('value') or e.get('secretRef')) for e in env):continue
        slot='provider-'+SECRETS[service][name].removeprefix('pilot-')
        secrets=[s for s in secrets if s['name']!=slot]+[{'name':slot,'keyVaultUrl':uri,'identity':identity}]
        env=[e for e in env if e['name']!=name]+[{'name':name,'secretRef':slot}]
    for name,value in config.items():
        if any(e['name']==name and (e.get('value') or e.get('secretRef')) for e in env):continue
        env.append({'name':name,'value':value})
    template['containers'][0]['env']=env
    template['revisionSuffix']='providers-'+time.strftime('%Y%m%d%H%M%S',time.gmtime())
    return {'location':app['location'],'identity':app['identity'],'properties':{'configuration':{'secrets':secrets},'template':template}}

def main(argv=None):
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--backend-env',type=Path,required=True)
    parser.add_argument('--comms-env',type=Path,required=True)
    parser.add_argument('--apply',action='store_true')
    parser.add_argument('--bind',action='store_true')
    parser.add_argument('--quarantine-unknown-assignments',action='store_true',help='Explicitly omit malformed assignment names; report only line numbers; never modify the source')
    args=parser.parse_args(argv)
    try:
        if args.bind and not args.apply:raise SafeFailure('BIND_REQUIRES_APPLY')
        from azure.cli.core import get_default_cli
        from azure.cli.core._profile import Profile
        import requests
        profile=Profile(cli_ctx=get_default_cli())
        if profile.get_subscription()['id']!=SUBSCRIPTION:raise SafeFailure('SUBSCRIPTION_NOT_PILOT')
        def request(method,url,audience,body=None,accepted=(200,)):
            if not (url.startswith(ARM+GROUP+'/') or url.startswith(VAULT+'/')):raise SafeFailure('DESTINATION_NOT_AUTHORIZED')
            token=profile.get_raw_token(resource=audience)[0][2]['accessToken']
            response=requests.request(method,url,headers={'Authorization':'Bearer '+token},json=body,timeout=60,allow_redirects=False)
            if response.status_code not in accepted:raise SafeFailure('PROVIDER_OPERATION_HTTP_'+str(response.status_code))
            return response
        warnings={'core':[],'comms':[]}
        sources={service:parse_env(path.read_text(encoding='utf-8-sig'),args.quarantine_unknown_assignments,warnings[service])
                 for service,path in [('core',args.backend_env),('comms',args.comms_env)]}
        names=request('GET',VAULT+'/secrets?api-version=7.4','https://vault.azure.net').json()
        if names.get('nextLink'):raise SafeFailure('KEY_VAULT_PAGINATION_REQUIRES_REVIEW')
        existing={entry['id'].split('/')[-1] for entry in names.get('value',[])}
        plan=build_plan(sources,existing)
        report={'variables':plan,'quarantinedAssignmentLines':warnings,'secretsStored':[],'runtimeRevisions':[],'valuesPrinted':False,'billableComputeCreated':0}
        if args.apply:
            refs={'core':{},'comms':{}}
            for row in plan:
                if row['action'] not in {'IMPORT_MISSING_SECRET','KEEP_EXISTING_SECRET'}:continue
                service,name,secret=row['service'],row['name'],row['secretName']
                uri=VAULT+'/secrets/'+secret
                if row['action']=='IMPORT_MISSING_SECRET':
                    receipt=request('PUT',uri+'?api-version=7.4','https://vault.azure.net',{'value':sources[service][name],'attributes':{'enabled':True},'tags':{'application':'gymvip','environment':'pilot','service':service}},(200,)).json()
                    uri=receipt['id'];report['secretsStored'].append(secret)
                refs[service][name]=uri
            if args.bind:
                for service,appname in APPS.items():
                    if not refs[service]:continue
                    url=ARM+GROUP+'/providers/Microsoft.App/containerApps/'+appname+'?api-version=2024-03-01'
                    app=request('GET',url,ARM+'/').json()
                    if app['properties']['provisioningState']!='Succeeded':raise SafeFailure('APP_UPDATE_ALREADY_RUNNING')
                    if app['properties']['configuration']['ingress']['external']!=(service=='core'):raise SafeFailure('INGRESS_BOUNDARY_CHANGED')
                    ids=app.get('identity',{}).get('userAssignedIdentities',{})
                    if len(ids)!=1:raise SafeFailure('IDENTITY_REQUIRES_REVIEW')
                    identity,metadata=next(iter(ids.items()));principal=metadata['principalId']
                    for name in refs[service]:
                        scope=GROUP+'/providers/Microsoft.KeyVault/vaults/kv-gymvip-061cddc/secrets/'+SECRETS[service][name]
                        role=f'/subscriptions/{SUBSCRIPTION}/providers/Microsoft.Authorization/roleDefinitions/4633458b-17de-408a-b874-0445c86b69e6'
                        assignment=str(uuid.uuid5(uuid.NAMESPACE_URL,scope.lower()+principal+role))
                        request('PUT',ARM+scope+'/providers/Microsoft.Authorization/roleAssignments/'+assignment+'?api-version=2022-04-01',ARM+'/',{'properties':{'roleDefinitionId':role,'principalId':principal,'principalType':'ServicePrincipal'}},(200,201))
                    config={}
                    if service=='core':
                        config['APIPERUDEV_ENABLED']='true'
                        config['APIPERUDEV_BASE_URL']=provider_url(sources[service].get('APIPERUDEV_BASE_URL','https://api.apiperu.dev'))
                        dsn=sources[service].get('SENTRY_DSN','')
                        parsed=urlparse(dsn)
                        if dsn and parsed.scheme=='https' and parsed.username and not parsed.password and not parsed.query and not parsed.fragment and parsed.hostname and parsed.hostname.endswith(('.ingest.sentry.io','.ingest.us.sentry.io','.ingest.de.sentry.io')):
                            config['SENTRY_DSN']=dsn;config['SENTRY_ENVIRONMENT']='pilot-azure'
                    else:
                        for name in CONFIG[service]:
                            value=sources[service].get(name,'')
                            if value and '\r' not in value and '\n' not in value and len(value)<300:config[name]=value
                    body=runtime_body(app,service,refs[service],identity,config)
                    # Allow the new least-privilege secret permissions to propagate.
                    time.sleep(10)
                    result=request('PATCH',url,ARM+'/',body,(200,201,202))
                    report['runtimeRevisions'].append({'service':service,'requestedSuffix':body['properties']['template']['revisionSuffix'],'http':result.status_code,'verifiedReady':False})
        output=Path('target/v6-provider-secrets-plan.json');output.parent.mkdir(exist_ok=True)
        output.write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
        print(json.dumps(report,ensure_ascii=True))
        return 0
    except SafeFailure as error:print(json.dumps({'state':'BLOCKED','code':str(error),'valuesPrinted':False}));return 2
    except Exception:print(json.dumps({'state':'BLOCKED','code':'PRIVATE_OPERATOR_FAILURE','valuesPrinted':False}));return 2

if __name__=='__main__':sys.exit(main())
