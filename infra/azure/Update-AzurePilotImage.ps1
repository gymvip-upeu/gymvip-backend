[CmdletBinding()]
param(
  [Parameter(Mandatory)][ValidateSet('core','comms')][string]$Service,
  [Parameter(Mandatory)][string]$Image,
  [Parameter(Mandatory)][string]$SourceSha,
  [switch]$Apply,
  [switch]$AllowPublicApi,
  [switch]$AllowPortalOrigin
)
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'PilotUpdatePolicy.ps1')
$name=if($Service -eq 'core'){'gymvip-api-pilot'}else{'gymvip-comms-pilot'}
$raw=& az resource show -g rg-gymvip --resource-type Microsoft.App/containerApps -n $name --api-version 2024-03-01 -o json
if($LASTEXITCODE -ne 0){throw 'La aplicacion debe existir; no se aprovisionara'}
$app=$raw|ConvertFrom-Json
$plan=Assert-PilotUpdate -App $app -Service $Service -Image $Image -SourceSha $SourceSha -AllowPublicApi:$AllowPublicApi -AllowPortalOrigin:$AllowPortalOrigin
$repo=if($Service -eq 'core'){'gymvip-backend'}else{'gymvip-comunicaciones'}
$tagDigest=& az acr repository show -n gymvippilot061cddc --image "${repo}:$SourceSha" --query digest -o tsv
if($LASTEXITCODE -ne 0 -or $Image -cne "gymvippilot061cddc.azurecr.io/$repo@$tagDigest"){throw 'Digest no coincide con etiqueta SHA aprobada'}
$plan|ConvertTo-Json -Compress
if(!$Apply){return}
if($env:GYMVIP_PILOT_APPLY_APPROVED -cne 'PILOT_ONLY_NO_RENDER'){throw 'Falta aprobacion explicita de actualizacion'}
$out=Join-Path (Split-Path (Split-Path $PSScriptRoot -Parent) -Parent) 'target/pilot-update'
New-Item -ItemType Directory -Force -Path $out|Out-Null
$plan|ConvertTo-Json|Set-Content (Join-Path $out 'plan.json') -Encoding utf8
# Update only one existing app. Portal opt-in adds only its own exact HTTPS CORS origin.
# Never invoke deployment/create, secrets, ingress,
# firewall, identity, scale or database mutations here. An image rollback does not
# undo Flyway; the operator must approve data compatibility first.
$payload=Join-Path $out 'image-patch.json'
New-PilotImagePatch -App $app -Image $Image -SourceSha $SourceSha -AllowPortalOrigin:$AllowPortalOrigin|ConvertTo-Json -Depth 40|Set-Content $payload -Encoding utf8
# ARM PATCH avoids dependence on an optional local Azure CLI extension.
& az rest --method patch --url "https://management.azure.com$($app.id)?api-version=2024-03-01" --body "@$payload" -o none
if($LASTEXITCODE -ne 0){throw 'Actualizacion fallo; consultar antes de reintentar'}
for($attempt=0;$attempt -lt 30;$attempt++){
  $state=& az resource show --ids $app.id --api-version 2024-03-01 --query '{state:properties.provisioningState,latest:properties.latestRevisionName,ready:properties.latestReadyRevisionName,image:properties.template.containers[0].image}' -o json
  if($LASTEXITCODE -ne 0){throw 'No se pudo verificar revision'}
  $s=$state|ConvertFrom-Json
  if($s.state -eq 'Failed'){throw 'Revision fallida; usar plan de rollback revisado'}
  if($s.state -eq 'Succeeded' -and $s.latest -eq $s.ready -and $s.image -ceq $Image){
    $s|ConvertTo-Json|Set-Content (Join-Path $out 'revision.json') -Encoding utf8
    Write-Output 'REVISION_READY: pendiente smoke HTTP/autenticacion desde red autorizada; no implica entrega de proveedores.'
    return
  }
  Start-Sleep -Seconds 10
}
throw 'Readiness no acreditado dentro de 5 minutos; no se ejecuta rollback de datos automatico'
