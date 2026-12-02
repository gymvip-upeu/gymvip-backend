"""Offline only. Fixtures never read owner credentials or contact providers."""
import base64
import copy
import importlib.util
import json
from pathlib import Path
import unittest
from unittest.mock import patch
from io import StringIO
from contextlib import redirect_stdout

SPEC=importlib.util.spec_from_file_location('orders_pilot',Path(__file__).with_name('Configure-OrdersPilot.py'))
operator=importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(operator)
ORG='11111111-1111-4111-8111-111111111111'
GROUP='/subscriptions/061cddc6-f259-4a36-a20d-fc0cbda8d8c8/resourceGroups/rg-gymvip'
IDENTITY=GROUP+'/providers/Microsoft.ManagedIdentity/userAssignedIdentities/id-gymvip-pilot'
VAULT='https://kv-gymvip-061cddc.vault.azure.net'
REFERENCE=VAULT+'/secrets/pilot-mercadopago-orders-sandbox/'+'a'*32
PRINCIPAL='aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa'
SOURCE={'MERCADOPAGO_ACCESS_TOKEN':'TEST-fixture-only-1234567890','MERCADOPAGO_COLLECTOR_ID':'1234567','MERCADOPAGO_WEBHOOK_SECRET':'fixture-signature-1234567890'}

def app():
    return {'id':GROUP+'/providers/Microsoft.App/containerApps/gymvip-api-pilot','location':'westus',
        'identity':{'type':'UserAssigned','userAssignedIdentities':{IDENTITY:{'principalId':PRINCIPAL,'clientId':'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb'}}},
        'properties':{'provisioningState':'Succeeded','latestRevisionName':'gymvip-api-pilot--previous','latestReadyRevisionName':'gymvip-api-pilot--previous',
            'environmentId':GROUP+'/providers/Microsoft.App/managedEnvironments/env-gymvip',
            'configuration':{'activeRevisionsMode':'Single','ingress':{'external':True,'targetPort':8080,'fqdn':'gymvip-api-pilot.salmonwave-b60d55e2.westus.azurecontainerapps.io','allowInsecure':False},
                'secrets':[{'name':'db-private','keyVaultUrl':VAULT+'/secrets/core-password/'+'b'*32,'identity':IDENTITY}],
                'registries':[{'server':'gymvippilot061cddc.azurecr.io','identity':IDENTITY}]},
            'template':{'revisionSuffix':'previous','scale':{'minReplicas':0,'maxReplicas':1},'containers':[{'name':'core',
                'image':'gymvippilot061cddc.azurecr.io/gymvip-backend@sha256:'+'a'*64,'resources':{'cpu':0.5,'memory':'1Gi'},
                'env':[{'name':'DB_PASSWORD','secretRef':'db-private'},{'name':'JWT_SECRET','secretRef':'jwt-private'},
                    {'name':'FIREBASE_PROJECT_ID','value':'fixture-project'},{'name':'COMMS_MODE','value':'REAL'},
                    {'name':'CORS_ALLOWED_ORIGINS','value':'https://gymvip-frontend.vercel.app'},
                    {'name':'CORS_PUBLIC_ALLOWED_ORIGINS','value':'https://gymvip.vercel.app'},
                    {'name':'CULQI_LIVE_ENABLED','value':'false'}]}]}}}

def fixture_merge(target,patch_body):
    result=copy.deepcopy(target)
    for key,value in patch_body.items():
        if isinstance(value,dict):result[key]=fixture_merge(result.get(key,{}),value)
        elif value is None:result.pop(key,None)
        else:result[key]=copy.deepcopy(value)
    return result

class OrdersPilotTest(unittest.TestCase):
    def test_literal_env_and_duplicates(self):
        self.assertEqual({'TOKEN':'abc==xyz'},operator.parse_env('TOKEN="abc==xyz"'))
        with self.assertRaises(operator.SafeFailure):operator.parse_env('TOKEN=one\nTOKEN=two')

    def test_map_has_only_exact_pilot_organization_and_three_fields(self):
        encoded=operator.credential_map(SOURCE)
        actual=json.loads(base64.b64decode(encoded)) if encoded else None
        self.assertEqual({ORG:{'accessToken':SOURCE['MERCADOPAGO_ACCESS_TOKEN'],'collectorId':'1234567','webhookSecret':SOURCE['MERCADOPAGO_WEBHOOK_SECRET']}},actual)

    def test_bad_private_inputs_are_rejected_without_values(self):
        for name,value in [('MERCADOPAGO_ACCESS_TOKEN','private-invalid'),('MERCADOPAGO_COLLECTOR_ID','0'),('MERCADOPAGO_WEBHOOK_SECRET','private short'),('MERCADOPAGO_WEBHOOK_SECRET','x'*256)]:
            source=dict(SOURCE);source[name]=value
            with self.subTest(name=name):
                with self.assertRaises(operator.SafeFailure) as error:operator.credential_map(source)
                self.assertNotIn(value,str(error.exception))

    def test_different_existing_source_map_is_never_overwritten(self):
        source=dict(SOURCE);source['MERCADOPAGO_SANDBOX_CREDENTIALS_BASE64']=base64.b64encode(b'{"other":{}}').decode()
        with self.assertRaises(operator.SafeFailure):operator.credential_map(source)

    def test_existing_map_comparison_is_semantic_but_rejects_extra_company(self):
        expected=base64.b64encode(json.dumps({ORG:{'accessToken':'TEST-fixture','collectorId':'1234567','webhookSecret':'fixture'}}).encode()).decode()
        same=base64.b64encode(json.dumps(json.loads(base64.b64decode(expected)),sort_keys=True).encode()).decode()
        self.assertIsNone(operator.check_existing_map(same,expected))
        with self.assertRaises(operator.SafeFailure):operator.check_existing_map(base64.b64encode(b'{"other":{}}').decode(),expected)

    def test_runtime_preserves_every_unrelated_setting(self):
        original=app();snapshot=copy.deepcopy(original);body=operator.runtime_body(original,REFERENCE)
        self.assertEqual({'properties'},set(body))
        self.assertEqual({'secrets'},set(body['properties']['configuration']))
        self.assertEqual({'containers','revisionSuffix'},set(body['properties']['template']))
        body=fixture_merge(original,body)
        self.assertEqual(snapshot,original)
        self.assertEqual(original['identity'],body['identity'])
        self.assertEqual(original['properties']['configuration']['ingress'],body['properties']['configuration']['ingress'])
        self.assertEqual(original['properties']['template']['scale'],body['properties']['template']['scale'])
        self.assertEqual(original['properties']['template']['containers'][0]['image'],body['properties']['template']['containers'][0]['image'])
        env=body['properties']['template']['containers'][0]['env']
        for entry in original['properties']['template']['containers'][0]['env']:self.assertIn(entry,env)
        changed={e['name']:e for e in env if e['name'].startswith('MERCADOPAGO_')}
        self.assertEqual({'MERCADOPAGO_SANDBOX_CREDENTIALS_BASE64','MERCADOPAGO_SANDBOX_ENABLED','MERCADOPAGO_RETURN_URL','MERCADOPAGO_WEBHOOK_BASE_URL'},set(changed))
        self.assertEqual('true',changed['MERCADOPAGO_SANDBOX_ENABLED']['value'])
        self.assertNotIn('value',changed['MERCADOPAGO_SANDBOX_CREDENTIALS_BASE64'])

    def test_runtime_rejects_unversioned_or_wrong_secret_reference(self):
        for uri in [VAULT+'/secrets/pilot-mercadopago-orders-sandbox',REFERENCE.replace('orders-sandbox','other'),REFERENCE+'?secret=private']:
            with self.subTest(uri=uri), self.assertRaises(operator.SafeFailure):operator.runtime_body(app(),uri)

    def test_culqi_live_must_already_be_explicitly_false(self):
        for value in ['true','',None]:
            original=app();env=original['properties']['template']['containers'][0]['env']
            if value is None:env.pop()
            else:env[-1]['value']=value
            with self.assertRaises(operator.SafeFailure):operator.runtime_body(original,REFERENCE)

    def test_app_scope_scale_identity_and_ingress_fail_closed(self):
        variants=[]
        value=app();value['properties']['template']['scale']['maxReplicas']=2;variants.append(value)
        value=app();value['identity']['userAssignedIdentities']={IDENTITY+'-other':{}};variants.append(value)
        value=app();value['properties']['configuration']['ingress']['external']=False;variants.append(value)
        value=app();value['properties']['provisioningState']='Updating';variants.append(value)
        value=app();value['properties']['latestReadyRevisionName']='older';variants.append(value)
        value=app();value['properties']['environmentId']+='-other';variants.append(value)
        for value in variants:
            with self.assertRaises(operator.SafeFailure):operator.validate_app(value)

    def test_arm_resource_ids_allow_case_variants_without_changing_identity(self):
        original=app();metadata=original['identity']['userAssignedIdentities'].pop(IDENTITY)
        real_key=IDENTITY.lower();original['identity']['userAssignedIdentities'][real_key]=metadata
        original['id']=original['id'].lower();original['properties']['environmentId']=original['properties']['environmentId'].lower()
        self.assertEqual(PRINCIPAL,operator.validate_app(original))
        body=operator.runtime_body(original,REFERENCE)
        slot=next(s for s in body['properties']['configuration']['secrets'] if s['name']==operator.SLOT)
        self.assertEqual(real_key,slot['identity'])
        other=copy.deepcopy(original);other['identity']['userAssignedIdentities']={real_key+'-other':metadata}
        with self.assertRaises(operator.SafeFailure):operator.validate_app(other)

    def test_merchant_requires_test_user_peru_and_matching_collector(self):
        self.assertTrue(operator.validate_merchant({'id':1234567,'site_id':'MPE','tags':['test_user']},'1234567'))
        for value in [{'id':1234567,'site_id':'MPE','tags':[]},{'id':1234567,'site_id':'MLA','tags':['test_user']},{'id':7654321,'site_id':'MPE','tags':['test_user']}]:
            with self.assertRaises(operator.SafeFailure):operator.validate_merchant(value,'1234567')

    def test_revision_and_settings_are_rechecked_with_etag(self):
        before=app();self.assertEqual({'If-Match':'etag1'},operator.revision_headers(before,copy.deepcopy(before),'etag1','etag1'))
        after=copy.deepcopy(before);after['properties']['latestRevisionName']='changed'
        with self.assertRaises(operator.SafeFailure):operator.revision_headers(before,after)
        after=copy.deepcopy(before);after['properties']['template']['containers'][0]['env'].append({'name':'UNRELATED','value':'new'})
        with self.assertRaises(operator.SafeFailure):operator.revision_headers(before,after)
        with self.assertRaises(operator.SafeFailure):operator.revision_headers(before,before,'etag1','etag2')

    def test_only_secret_scope_role_for_core_identity(self):
        url,body=operator.role_assignment(PRINCIPAL)
        self.assertIsNotNone(url)
        self.assertIn('/secrets/pilot-mercadopago-orders-sandbox/providers/Microsoft.Authorization/roleAssignments/',url)
        self.assertTrue(body['properties']['roleDefinitionId'].endswith('/4633458b-17de-408a-b874-0445c86b69e6'))
        self.assertEqual(PRINCIPAL,body['properties']['principalId'])

    def test_bind_requires_both_apply_and_exact_explicit_gate(self):
        operator.validate_flags(False,False,None)
        operator.validate_flags(True,False,None)
        operator.validate_flags(True,True,'EXISTING_PILOT_TEST_ONLY')
        for apply,bind,gate in [(False,True,'EXISTING_PILOT_TEST_ONLY'),(True,True,None),(True,True,'true')]:
            with self.assertRaises(operator.SafeFailure):operator.validate_flags(apply,bind,gate)

class Response:
    def __init__(self,status=200,data=None,headers=None):self.status_code=status;self.data=data;self.headers=headers or {}
    def json(self):return copy.deepcopy(self.data)

class FakeClient:
    def __init__(self):
        self.app=app();self.secret=None;self.role=None;self.calls=[];self.return_status=200;self.real_merchant=False
        self.etag='etag1';self.change_before_patch=False;self.app_reads=0;self.health_status=200;self.stuck=False
        self.patch_timeout=False;self.exclusive_patch_flags=[];self.nullable_fields=False;self.nullable_secret_fields=False
    def request(self,method,url,body=None,accepted=(200,),headers=None,timeout=20,exclusive_no_etag=False):
        self.calls.append((method,url,copy.deepcopy(body),copy.deepcopy(headers)))
        if url==operator.APP_URL:
            if method=='GET':
                self.app_reads+=1
                if self.change_before_patch and self.app_reads>1:self.etag='etag2'
                value=copy.deepcopy(self.app)
                if self.nullable_fields:
                    for entry in value['properties']['template']['containers'][0]['env']:
                        entry['value' if entry.get('secretRef') else 'secretRef']=None
                if self.nullable_secret_fields:
                    for entry in value['properties']['configuration']['secrets']:
                        if entry.get('keyVaultUrl'):entry['value']=None
                return Response(data=value,headers={'ETag':self.etag})
            if method=='PATCH':
                self.exclusive_patch_flags.append(exclusive_no_etag)
                if not self.stuck:
                    self.app=fixture_merge(self.app,body)
                    revision='gymvip-api-pilot--'+body['properties']['template']['revisionSuffix']
                    self.app['properties']['latestRevisionName']=revision
                    self.app['properties']['latestReadyRevisionName']=revision
                    self.etag='etag3'
                if self.patch_timeout:raise operator.SafeFailure('AZURE_OPERATION_UNAVAILABLE')
                return Response(202,{})
        if url.startswith(operator.SECRET_URL):
            if method=='GET':return Response(200,self.secret) if self.secret else Response(404,{})
            if method=='PUT':
                self.secret={'value':body['value'],'id':REFERENCE,'attributes':{'enabled':True}}
                return Response(data=self.secret)
        if '/roleAssignments/' in url:
            if method=='GET':return Response(200,self.role) if self.role else Response(404,{})
            if method=='PUT':self.role=copy.deepcopy(body);return Response(201,self.role)
        raise AssertionError('Unexpected offline fixture request')
    def public_get(self,url,bearer=None,timeout=20):
        self.calls.append(('GET',url,None,None))
        if url==operator.RETURN_URL:return Response(self.return_status,{})
        if url==operator.MERCHANT_URL:return Response(data={'id':1234567,'site_id':'MPE','tags':[] if self.real_merchant else ['test_user']})
        if url==operator.API_URL+'/api/v1/health/readiness':return Response(self.health_status,{'status':'UP'})
        raise AssertionError('Unexpected public URL')

class OrdersPilotFlowTest(unittest.TestCase):
    def run_configure(self,client,apply=False,bind=False,**context):
        elapsed=[0]
        def clock():return elapsed[0]
        def sleep(seconds):
            self.assertLessEqual(seconds,10);elapsed[0]+=seconds
        try:result=operator.configure(client,SOURCE,apply,bind,'EXISTING_PILOT_TEST_ONLY',clock,sleep,**context)
        except TypeError:self.fail('Explicit exclusive context contract is missing')
        for value in SOURCE.values():self.assertNotIn(value,json.dumps(result))
        return result

    def test_dry_run_is_default_and_never_writes_or_calls_merchant(self):
        client=FakeClient();result=self.run_configure(client)
        self.assertEqual('PLANNED',result['state']);self.assertFalse(result['bound'])
        self.assertTrue(all(call[0]=='GET' for call in client.calls))
        self.assertFalse(any(call[1]==operator.MERCHANT_URL for call in client.calls))

    def test_apply_stores_only_map_and_scoped_permission_without_binding(self):
        client=FakeClient();result=self.run_configure(client,apply=True)
        self.assertEqual('STORED',result['state']);self.assertFalse(result['bound'])
        writes=[call for call in client.calls if call[0]!='GET']
        self.assertEqual(2,len(writes));self.assertTrue(all(call[0]=='PUT' for call in writes))
        self.assertEqual(operator.SECRET_URL+'?api-version=7.4',writes[0][1])
        self.assertNotIn('secret',str(client.app['properties']['template']['containers'][0]['env'][-1]))

    def test_identical_map_is_reused_and_other_map_is_never_replaced(self):
        client=FakeClient();client.secret={'id':REFERENCE,'value':operator.credential_map(SOURCE),'attributes':{'enabled':True}}
        self.run_configure(client,apply=True)
        self.assertFalse(any(call[0]=='PUT' and call[1].startswith(operator.SECRET_URL) for call in client.calls))
        client=FakeClient();client.secret={'id':REFERENCE,'value':base64.b64encode(b'{"other":{}}').decode(),'attributes':{'enabled':True}}
        with self.assertRaises(operator.SafeFailure):self.run_configure(client,apply=True)
        self.assertFalse(any(call[0]!='GET' for call in client.calls))

    def test_bind_verifies_merchant_return_and_preserves_if_match(self):
        client=FakeClient();result=self.run_configure(client,True,True)
        self.assertEqual('READY',result['state']);self.assertTrue(result['ready'])
        writes=[call for call in client.calls if call[0]=='PATCH']
        self.assertEqual(1,len(writes));self.assertEqual({'If-Match':'etag1'},writes[0][3])
        patch_index=client.calls.index(writes[0])
        self.assertLess(next(i for i,c in enumerate(client.calls) if c[1]==operator.MERCHANT_URL),patch_index)
        self.assertLess(next(i for i,c in enumerate(client.calls) if c[1]==operator.RETURN_URL),patch_index)
        self.assertFalse(any('/orders' in c[1] and c[0]=='POST' for c in client.calls))

    def test_real_merchant_return_redirect_and_changed_etag_cannot_bind(self):
        for mode in ['merchant','return','etag']:
            client=FakeClient()
            if mode=='merchant':client.real_merchant=True
            if mode=='return':client.return_status=302
            if mode=='etag':client.change_before_patch=True
            with self.subTest(mode=mode), self.assertRaises(operator.SafeFailure):self.run_configure(client,True,True)
            self.assertFalse(any(c[0]=='PATCH' for c in client.calls))

    def test_missing_empty_or_wildcard_etag_never_allows_patch(self):
        for value in [None,'',' ','*']:
            client=FakeClient();client.etag=value
            with self.subTest(etag=value):
                with self.assertRaises(operator.SafeFailure) as error:self.run_configure(client,True,True)
                self.assertEqual('APP_ETAG_REQUIRED',str(error.exception))
                self.assertFalse(any(call[0]=='PATCH' for call in client.calls))

    def test_rebinding_identical_configuration_checks_health_without_new_revision(self):
        client=FakeClient();initial=self.run_configure(client,True,True)
        client.calls.clear();repeated=self.run_configure(client,True,True)
        self.assertFalse(any(call[0]=='PATCH' for call in client.calls))
        self.assertEqual(initial['revision'],repeated['revision'])
        self.assertTrue(repeated['ready']);self.assertTrue(repeated['noOp'])
        for url in [operator.MERCHANT_URL,operator.RETURN_URL,operator.API_URL+'/api/v1/health/readiness']:
            self.assertTrue(any(call[1]==url for call in client.calls))

    def test_identical_configuration_with_failed_health_is_not_ready_or_rebound(self):
        client=FakeClient();self.run_configure(client,True,True)
        client.calls.clear();client.health_status=503
        with self.assertRaises(operator.SafeFailure):self.run_configure(client,True,True)
        self.assertFalse(any(call[0]=='PATCH' for call in client.calls))

    def test_changed_sandbox_setting_is_not_treated_as_no_op(self):
        client=FakeClient();self.run_configure(client,True,True)
        for entry in client.app['properties']['template']['containers'][0]['env']:
            if entry['name']=='MERCADOPAGO_SANDBOX_ENABLED':entry['value']='false'
        client.calls.clear();result=self.run_configure(client,True,True)
        self.assertTrue(result['ready']);self.assertEqual(1,len([call for call in client.calls if call[0]=='PATCH']))

    def test_blank_runtime_map_is_unset_not_a_different_credential(self):
        client=FakeClient();client.app['properties']['template']['containers'][0]['env'].append({'name':operator.MAP_NAME,'value':''})
        result=self.run_configure(client)
        self.assertEqual('PLANNED',result['state'])

    def test_network_allowlist_blocks_orders_post_and_other_identity(self):
        self.assertFalse(operator.allowed_request('POST','https://api.mercadopago.com/v1/orders'))
        self.assertFalse(operator.allowed_request('PATCH',operator.APP_URL.replace('api-pilot','comms-pilot')))
        self.assertFalse(operator.allowed_request('PUT',operator.ARM+operator.GROUP+'/providers/Microsoft.KeyVault/vaults/other'))
        profile=type('Profile',(),{'get_raw_token':lambda *_args,**_kw: (_ for _ in ()).throw(AssertionError('Token must not be requested'))})()
        with self.assertRaises(operator.SafeFailure):operator.Client(profile,None).request('POST','https://attacker.test')

    def test_readiness_timeout_is_bounded_and_never_reported_ready(self):
        client=FakeClient();client.stuck=True;elapsed=[0]
        def sleep(seconds):self.assertLessEqual(seconds,10);elapsed[0]+=seconds
        with self.assertRaises(operator.SafeFailure) as error:
            operator.configure(client,SOURCE,True,True,'EXISTING_PILOT_TEST_ONLY',lambda:elapsed[0],sleep)
        self.assertEqual('RUNTIME_READINESS_TIMEOUT',str(error.exception))
        self.assertLessEqual(elapsed[0],305)

    def test_exclusive_window_accepts_only_two_missing_etags_and_reports_no_cas(self):
        client=FakeClient();client.etag=None
        report=self.run_configure(client,True,True,exclusive_window=True,exclusive_attestation='ONE_ACTIVE_OPERATOR')
        self.assertTrue(report['ready']);self.assertTrue(report['exclusiveNoEtag']);self.assertFalse(report['atomicCAS'])
        self.assertEqual([True],client.exclusive_patch_flags)
        self.assertEqual({},next(call[3] for call in client.calls if call[0]=='PATCH'))
        self.assertEqual({'minReplicas':0,'maxReplicas':1},client.app['properties']['template']['scale'])

    def test_exclusive_window_never_bypasses_empty_malformed_changed_or_one_missing_etag(self):
        for first,second in [('', ''),(' ', ' '),('*','*'),('etag1','etag2'),(None,'etag2'),('etag1',None)]:
            with self.subTest(first=first,second=second):
                try:
                    operator.revision_headers(app(),app(),first,second,exclusive_window=True,exclusive_attestation='ONE_ACTIVE_OPERATOR')
                except operator.SafeFailure:pass
                except TypeError:self.fail('Explicit exclusive context contract is missing')
                else:self.fail('Invalid ETag was bypassed')
        changed=app();changed['properties']['template']['scale']['minReplicas']=1
        try:operator.revision_headers(app(),changed,None,None,exclusive_window=True,exclusive_attestation='ONE_ACTIVE_OPERATOR')
        except operator.SafeFailure:pass
        except TypeError:self.fail('Explicit exclusive context contract is missing')
        else:self.fail('Changed snapshot was bypassed')

    def test_exclusive_window_needs_flag_and_exact_attestation(self):
        for flag,attestation in [(False,'ONE_ACTIVE_OPERATOR'),(True,None),(True,'yes')]:
            client=FakeClient();client.etag=None
            with self.subTest(flag=flag,attestation=attestation), self.assertRaises(operator.SafeFailure):
                self.run_configure(client,True,True,exclusive_window=flag,exclusive_attestation=attestation)
            self.assertFalse(any(call[0]=='PATCH' for call in client.calls))

    def test_patch_timeout_is_reconciled_by_get_without_second_patch(self):
        client=FakeClient();client.patch_timeout=True
        try:report=self.run_configure(client,True,True)
        except operator.SafeFailure:self.fail('Uncertain PATCH must be reconciled through GET')
        self.assertTrue(report['ready']);self.assertTrue(report['reconciledAfterTimeout'])
        self.assertEqual(1,len([call for call in client.calls if call[0]=='PATCH']))
        self.assertTrue(any(call[1]==operator.API_URL+'/api/v1/health/readiness' for call in client.calls))

    def test_unobserved_timed_out_patch_never_retries_or_rolls_back(self):
        client=FakeClient();client.patch_timeout=True;client.stuck=True
        with self.assertRaises(operator.SafeFailure) as failure:self.run_configure(client,True,True)
        self.assertEqual('RUNTIME_READINESS_TIMEOUT',str(failure.exception))
        self.assertEqual(1,len([call for call in client.calls if call[0]=='PATCH']))
        self.assertTrue(any(call[0]=='GET' and call[1]==operator.APP_URL for call in client.calls))

    def test_sdk_transport_requires_attested_context_and_per_request_exception(self):
        profile=type('Profile',(),{'get_raw_token':lambda *_args,**_kw: [('unused','unused',{'accessToken':'fixture-private-token'})]})()
        requests=type('Requests',(),{'request':lambda *_args,**_kw: Response(202,{})})()
        body=operator.runtime_body(app(),REFERENCE)
        for context,flag in [({},True),({'exclusive_window':True,'exclusive_attestation':'ONE_ACTIVE_OPERATOR'},False)]:
            with self.assertRaises(operator.SafeFailure):
                operator.Client(profile,requests,**context).request('PATCH',operator.APP_URL,body,accepted=(202,),headers={},exclusive_no_etag=flag)
        client=operator.Client(profile,requests,exclusive_window=True,exclusive_attestation='ONE_ACTIVE_OPERATOR')
        self.assertEqual(202,client.request('PATCH',operator.APP_URL,body,accepted=(202,),headers={},exclusive_no_etag=True).status_code)
        for value in ['', '*', None]:
            with self.assertRaises(operator.SafeFailure):client.request('PATCH',operator.APP_URL,body,headers={'If-Match':value},exclusive_no_etag=True)

    def test_arm_nullable_env_fields_preserve_false_and_idempotent_binding(self):
        client=FakeClient();client.nullable_fields=True
        try:initial=self.run_configure(client,True,True)
        except operator.SafeFailure:self.fail('ARM null metadata must not change explicit false or binding semantics')
        client.calls.clear();repeated=self.run_configure(client,True,True)
        self.assertTrue(repeated['noOp']);self.assertEqual(initial['revision'],repeated['revision'])
        self.assertFalse(any(call[0]=='PATCH' for call in client.calls))

    def test_if_match_request_does_not_claim_unproven_arm_atomic_cas(self):
        report=self.run_configure(FakeClient(),True,True)
        self.assertFalse(report['atomicCAS']);self.assertTrue(report['ifMatchRequested']);self.assertFalse(report['exclusiveNoEtag'])

    def test_arm_nullable_secret_metadata_preserves_success_and_no_op(self):
        client=FakeClient();client.nullable_secret_fields=True
        try:initial=self.run_configure(client,True,True)
        except operator.SafeFailure:self.fail('ARM nullable metadata must not turn an applied binding into a mismatch')
        client.calls.clear();repeated=self.run_configure(client,True,True)
        self.assertTrue(repeated['noOp']);self.assertEqual(initial['revision'],repeated['revision'])
        self.assertFalse(any(call[0]=='PATCH' for call in client.calls))

    def test_no_op_does_not_report_an_if_match_request_that_was_not_sent(self):
        client=FakeClient();self.run_configure(client,True,True)
        client.calls.clear();report=self.run_configure(client,True,True)
        self.assertTrue(report['noOp']);self.assertFalse(report['ifMatchRequested'])
        self.assertFalse(any(call[0]=='PATCH' for call in client.calls))

    def test_main_rejects_bind_gate_before_reading_private_file(self):
        output=StringIO()
        with patch.object(operator.Path,'read_text') as read, patch.object(operator.Path,'write_text'), patch.object(operator.Path,'mkdir'), redirect_stdout(output):
            status=operator.main(['--backend-env',str(operator.ROOT/'.env'),'--bind'])
        self.assertEqual(2,status);read.assert_not_called()
        self.assertEqual('BIND_REQUIRES_APPLY',json.loads(output.getvalue())['code'])

if __name__=='__main__':unittest.main()
