[CmdletBinding()]
param(
  [Parameter(Mandatory)][ValidatePattern('^[a-f0-9]{40}$')][string]$SourceSha,
  [Parameter(Mandatory)][string]$Image,
  [switch]$Apply
)
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'PilotUpdatePolicy.ps1')
$raw=& az resource show -g rg-gymvip --resource-type Microsoft.App/containerApps -n gymvip-api-pilot --api-version 2024-03-01 -o json
if($LASTEXITCODE -ne 0){throw 'No se pudo verificar la API existente'}
$app=$raw|ConvertFrom-Json
$plan=Assert-PilotUpdate -App $app -Service core -Image $Image -SourceSha $SourceSha -AllowPublicApi
$revision=@($app.properties.template.containers[0].env|Where-Object name -eq 'APP_GIT_COMMIT')[0].value
if($app.properties.template.containers[0].image -cne $Image -or $revision -cne $SourceSha -or
   $app.properties.latestRevisionName -cne $app.properties.latestReadyRevisionName){throw 'Primero debe estar lista la revision aprobada'}
$configuration=$app.properties.configuration|ConvertTo-Json -Depth 40|ConvertFrom-Json
if(@($configuration.ingress.ipSecurityRestrictions).Count -eq 0){Write-Output 'API ya admite clientes HTTPS; verificar autenticacion y CORS.';return}
Write-Output 'PLAN: permitir entrada HTTPS a la API para Vercel y Android; CORS exacto, JWT, MS interno, secretos y escala conservados. No cambia PostgreSQL.'
if(!$Apply){return}
if($env:GYMVIP_PILOT_WEB_ACCESS_APPROVED -cne 'API_FOR_VERCEL_AND_ANDROID'){throw 'Falta autorizacion explicita de acceso publico a la API'}
$out=Join-Path (Split-Path (Split-Path $PSScriptRoot -Parent) -Parent) 'target/pilot-web-access'
New-Item -ItemType Directory -Force -Path $out|Out-Null
$configuration.ingress|ConvertTo-Json -Depth 20|Set-Content (Join-Path $out 'previous-ingress.json') -Encoding utf8
$configuration.ingress.ipSecurityRestrictions=@()
$payload=Join-Path $out 'web-access-patch.json'
@{properties=@{configuration=$configuration}}|ConvertTo-Json -Depth 40|Set-Content $payload -Encoding utf8
& az rest --method patch --url "https://management.azure.com$($app.id)?api-version=2024-03-01" --body "@$payload" -o none
if($LASTEXITCODE -ne 0){throw 'No se pudo habilitar el acceso; consultar el estado antes de reintentar'}
Write-Output 'PATCH aplicado solo a configuracion de la API; comprobar HTTP, autenticacion y CORS antes de declarar listo.'
