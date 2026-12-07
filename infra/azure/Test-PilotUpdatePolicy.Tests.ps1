$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'PilotUpdatePolicy.ps1')
$prefix='/subscriptions/061cddc6-f259-4a36-a20d-fc0cbda8d8c8/resourceGroups/rg-gymvip/providers/Microsoft.App'
function Fixture($service){
  $core=$service -eq 'core';$name=if($core){'gymvip-api-pilot'}else{'gymvip-comms-pilot'}
  [pscustomobject]@{name=$name;id="$prefix/containerApps/$name";properties=[pscustomobject]@{
    provisioningState='Succeeded';managedEnvironmentId="$prefix/managedEnvironments/env-gymvip"
    configuration=[pscustomobject]@{ingress=[pscustomobject]@{external=$core;allowInsecure=$false;ipSecurityRestrictions=@(@{action='Allow';ipAddressRange='192.0.2.1/32'})}}
    template=[pscustomobject]@{scale=[pscustomobject]@{minReplicas=0;maxReplicas=1};containers=@([pscustomobject]@{image='previous-digest';env=@(
      @{name='COMMS_SERVICE_TOKEN';secretRef='service-token'},@{name='CULQI_LIVE_ENABLED';value='false'},
      @{name='APP_COMMS_URL';value='https://gymvip-comms-pilot.internal.example.azurecontainerapps.io'},
      @{name='COMMS_MODE';value='simulation'},@{name='EMAIL_MODE';value='simulation'}
    )})}
  }}
}
$sha='a'*40;$digest='b'*64;$count=0
foreach($service in @('core','comms')){
  $repository=if($service -eq 'core'){'gymvip-backend'}else{'gymvip-comunicaciones'}
  $image="gymvippilot061cddc.azurecr.io/$repository@sha256:$digest"
  $plan=Assert-PilotUpdate (Fixture $service) $service $image $sha
  if($plan.apply -or $plan.previousImage -ne 'previous-digest'){throw 'Plan debe conservar imagen anterior sin aplicar'};$count++
  foreach($mutation in @('otherApp','otherSubscription','otherEnvironment','scaling','insecure','token','mode')){
    $app=Fixture $service
    switch($mutation){
      otherApp {$app.name='other'}
      otherSubscription {$app.id=$app.id.Replace('061cddc6-f259-4a36-a20d-fc0cbda8d8c8','00000000-0000-4000-8000-000000000001')}
      otherEnvironment {$app.properties.managedEnvironmentId='other'}
      scaling {$app.properties.template.scale.maxReplicas=2}
      insecure {$app.properties.configuration.ingress.allowInsecure=$true}
      token {$app.properties.template.containers[0].env[0].secretRef=$null}
      mode {if($service -eq 'core'){$app.properties.template.containers[0].env[1].value='true'}else{$app.properties.configuration.ingress.external=$true}}
    }
    $rejected=$false;try{Assert-PilotUpdate $app $service $image $sha|Out-Null}catch{$rejected=$true}
    if(!$rejected){throw "No rechazo $service/$mutation"};$count++
  }
  foreach($bad in @(('registry.example/repo@sha256:'+ $digest),('gymvippilot061cddc.azurecr.io/'+$repository+':latest'))){
    $rejected=$false;try{Assert-PilotUpdate (Fixture $service) $service $bad $sha|Out-Null}catch{$rejected=$true}
    if(!$rejected){throw 'Imagen insegura aceptada'};$count++
  }
}
$app=Fixture 'core'
$app.properties.configuration.ingress.ipSecurityRestrictions=@()
$app.properties.template.containers[0].env += @(
  @{name='CORS_ALLOWED_ORIGINS';value='https://gymvip-frontend.vercel.app'},
  @{name='CORS_PUBLIC_ALLOWED_ORIGINS';value='https://gymvip.vercel.app'}
)
$coreImage="gymvippilot061cddc.azurecr.io/gymvip-backend@sha256:$digest"
Assert-PilotUpdate -App $app -Service core -Image $coreImage -SourceSha $sha -AllowPublicApi | Out-Null
$count++
$rejected=$false;try{Assert-PilotUpdate -App $app -Service core -Image $coreImage -SourceSha $sha|Out-Null}catch{$rejected=$true}
if(!$rejected){throw 'Ingreso publico exige autorizacion explicita'};$count++
$app.properties.template.containers[0].env[-1].value='*'
$rejected=$false;try{Assert-PilotUpdate -App $app -Service core -Image $coreImage -SourceSha $sha -AllowPublicApi|Out-Null}catch{$rejected=$true}
if(!$rejected){throw 'API publica no admite CORS comodin'};$count++
foreach($service in @('core','comms')){
  $app=Fixture $service
  $original=$app|ConvertTo-Json -Depth 40 -Compress
  $patch=New-PilotImagePatch -App $app -Image 'approved-image' -SourceSha $sha
  if($patch.properties.Keys.Count -ne 1 -or !$patch.properties.ContainsKey('template')){throw 'PATCH no debe cambiar red, secretos ni identidad'};$count++
  if(($app|ConvertTo-Json -Depth 40 -Compress) -cne $original){throw 'PATCH altero el snapshot original'};$count++
  if($patch.properties.template.containers[0].image -cne 'approved-image' -or
     @($patch.properties.template.containers[0].env|Where-Object name -eq 'APP_GIT_COMMIT')[0].value -cne $sha){throw 'PATCH no conserva imagen/SHA'};$count++
  if(@($patch.properties.template.containers[0].env|Where-Object name -eq 'COMMS_SERVICE_TOKEN')[0].secretRef -cne 'service-token'){throw 'PATCH cambio referencia privada'};$count++
}
function PortalFixture {
  $app=Fixture 'core'
  $app.properties.configuration.ingress.ipSecurityRestrictions=@()
  $app.properties.configuration.ingress|Add-Member -NotePropertyName fqdn -NotePropertyValue 'gymvip-api-pilot.salmonwave-b60d55e2.westus.azurecontainerapps.io'
  $app.properties.template.containers[0].env += @(
    @{name='CORS_ALLOWED_ORIGINS';value='https://gymvip-frontend.vercel.app'},
    @{name='CORS_PUBLIC_ALLOWED_ORIGINS';value='https://gymvip.vercel.app'}
  )
  return $app
}
$portalCors='https://gymvip-frontend.vercel.app,https://gymvip-api-pilot.salmonwave-b60d55e2.westus.azurecontainerapps.io'
$app=PortalFixture
Assert-PilotUpdate -App $app -Service core -Image $coreImage -SourceSha $sha -AllowPublicApi -AllowPortalOrigin|Out-Null;$count++
$original=$app|ConvertTo-Json -Depth 40 -Compress
$patch=New-PilotImagePatch -App $app -Image $coreImage -SourceSha $sha -AllowPortalOrigin
$cors=@($patch.properties.template.containers[0].env|Where-Object name -eq 'CORS_ALLOWED_ORIGINS')
if($cors.Count -ne 1 -or $cors[0].value -cne $portalCors){throw 'Portal debe agregar solo su propio origen HTTPS exacto'};$count++
$expected=New-PilotImagePatch -App $app -Image $coreImage -SourceSha $sha
@($expected.properties.template.containers[0].env|Where-Object name -eq 'CORS_ALLOWED_ORIGINS')[0].value=$portalCors
if(($patch|ConvertTo-Json -Depth 40 -Compress) -cne ($expected|ConvertTo-Json -Depth 40 -Compress)){throw 'Portal cambio datos fuera de imagen/SHA/CORS'};$count++
if(($app|ConvertTo-Json -Depth 40 -Compress) -cne $original){throw 'Portal altero snapshot original'};$count++
@($app.properties.template.containers[0].env|Where-Object name -eq 'CORS_ALLOWED_ORIGINS')[0].value=$portalCors
Assert-PilotUpdate -App $app -Service core -Image $coreImage -SourceSha $sha -AllowPublicApi -AllowPortalOrigin|Out-Null;$count++
$rejected=$false;try{Assert-PilotUpdate -App $app -Service core -Image $coreImage -SourceSha $sha -AllowPublicApi|Out-Null}catch{$rejected=$true}
if(!$rejected){throw 'Portal exige opcion explicita para origen adicional'};$count++
foreach($mutation in @('foreignOrigin','wrongHost','missingPublicApproval')){
  $app=PortalFixture
  switch($mutation){
    foreignOrigin {@($app.properties.template.containers[0].env|Where-Object name -eq 'CORS_ALLOWED_ORIGINS')[0].value=$portalCors+',https://foreign.example.test'}
    wrongHost {$app.properties.configuration.ingress.fqdn='foreign.example.test'}
  }
  $rejected=$false
  try{Assert-PilotUpdate -App $app -Service core -Image $coreImage -SourceSha $sha -AllowPublicApi:($mutation -ne 'missingPublicApproval') -AllowPortalOrigin|Out-Null}catch{$rejected=$true}
  if(!$rejected){throw "Portal no rechazo $mutation"};$count++
}
Write-Output "APROBADO: $count escenarios de politica, sin Azure ni secretos"
