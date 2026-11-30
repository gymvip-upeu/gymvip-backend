[CmdletBinding()]
param([switch]$PreviewOnly)
$ErrorActionPreference='Stop'
$repo=Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$target=Join-Path $repo 'target'
$foundation=Get-Content (Join-Path $target 'azure-pilot-foundation-result.json') -Raw | ConvertFrom-Json
$identities=Get-Content (Join-Path $target 'azure-pilot-identities-result.json') -Raw | ConvertFrom-Json
if($foundation.state -ne 'Succeeded' -or $identities.state -ne 'Succeeded'){throw 'Falta verificación del piloto existente'}
$registry=$foundation.outputs.registryServer.value
if($registry -notmatch '^gymvippilot[a-f0-9]{7}\.azurecr\.io$'){throw 'Registro ajeno al piloto'}
$registryName=$registry.Split('.')[0]
$server=$foundation.outputs.databaseHost.value.Split('.')[0]
if($server -notmatch '^pg-gymvip-pilot-[a-f0-9]{7}$'){throw 'Servidor ajeno al piloto'}
$coreDigest=& az acr repository show --name $registryName --image gymvip-backend:9ab6a97 --query digest -o tsv
if($LASTEXITCODE -ne 0 -or $coreDigest -notmatch '^sha256:[a-f0-9]{64}$'){throw 'Falta imagen core aprobada'}
$commsDigest=& az acr repository show --name $registryName --image gymvip-comunicaciones:5699401 --query digest -o tsv
if($LASTEXITCODE -ne 0 -or $commsDigest -notmatch '^sha256:[a-f0-9]{64}$'){throw 'Falta imagen comunicaciones aprobada'}
$environmentId=& az resource show --resource-group rg-gymvip --resource-type Microsoft.App/managedEnvironments --name env-gymvip --api-version 2024-03-01 --query id -o tsv
if($LASTEXITCODE -ne 0 -or !$environmentId){throw 'No existe el entorno que debe reutilizarse'}
$environmentJson=& az resource show --ids $environmentId --api-version 2026-07-01 --query '{mode:properties.environmentMode,state:properties.provisioningState}' -o json
if($LASTEXITCODE -ne 0){throw 'No se pudo verificar el modo real del entorno'}
$environmentState=$environmentJson | ConvertFrom-Json
if($environmentState.mode -ne 'WorkloadProfiles' -or $environmentState.state -ne 'Succeeded'){throw 'El entorno debe ser WorkloadProfiles y Succeeded; no reintentar mientras se actualiza ni usar Express con Key Vault'}
$operatorIp=& az postgres flexible-server firewall-rule show --resource-group rg-gymvip --server-name $server --name temporary-operator --query startIpAddress -o tsv
if($LASTEXITCODE -ne 0 -or $operatorIp -notmatch '^\d{1,3}(\.\d{1,3}){3}$'){throw 'Falta IP de operador para ingreso restringido'}
$values=@{
  existingEnvironmentId=$environmentId
  coreIdentityId=$identities.outputs.coreIdentityId.value
  commsIdentityId=$identities.outputs.commsIdentityId.value
  registryServer=$registry
  coreImage="$registry/gymvip-backend@$coreDigest"
  commsImage="$registry/gymvip-comunicaciones@$commsDigest"
  vaultUri="https://$($foundation.outputs.vaultName.value).vault.azure.net/"
  operatorIp=$operatorIp
  allowedOrigins='https://gymvip-frontend.vercel.app'
  publicAllowedOrigins='https://gymvip.vercel.app'
  coreRevision='9ab6a97aaaff58eccdc71f0c01b67258fee11ec3'
}
$params=@{};foreach($entry in $values.GetEnumerator()){$params[$entry.Key]=@{value=$entry.Value}}
$parameterPath=Join-Path $target 'azure-pilot-runtime.parameters.json'
@{parameters=$params} | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $parameterPath -Encoding utf8
$templatePath=Join-Path $target 'azure-pilot-runtime-apply.json'
& az bicep build --file (Join-Path $PSScriptRoot 'pilot-runtime.bicep') --outfile $templatePath
if($LASTEXITCODE -ne 0){throw 'Plantilla runtime inválida'}
& az deployment group what-if --resource-group rg-gymvip --name gymvip-pilot-runtime --template-file $templatePath --parameters "@$parameterPath" --result-format ResourceIdOnly --no-pretty-print -o json > (Join-Path $target 'azure-pilot-runtime-whatif.json')
if($LASTEXITCODE -ne 0){throw 'What-if runtime rechazado'}
$preview=Get-Content (Join-Path $target 'azure-pilot-runtime-whatif.json') -Raw | ConvertFrom-Json
if(@($preview.changes | Where-Object changeType -eq 'Delete').Count){throw 'El piloto no permite borrar recursos'}
Write-Output "PILOT_RUNTIME_WHATIF_OK=$(@($preview.changes).Count)"
if($PreviewOnly){return}
& az deployment group create --resource-group rg-gymvip --name gymvip-pilot-runtime --template-file $templatePath --parameters "@$parameterPath" --no-wait -o none
if($LASTEXITCODE -ne 0){throw 'No se pudo iniciar runtime'}
$allowed=@{}
for($attempt=0;$attempt -lt 45;$attempt++){
  $state=& az deployment group show --resource-group rg-gymvip --name gymvip-pilot-runtime --query properties.provisioningState -o tsv
  Write-Output "PILOT_RUNTIME_STATE=$state"
  if($state -eq 'Succeeded'){
    & az deployment group show --resource-group rg-gymvip --name gymvip-pilot-runtime --query '{state:properties.provisioningState,outputs:properties.outputs}' -o json > (Join-Path $target 'azure-pilot-runtime-result.json')
    Write-Output 'ARM aplicado; comprobar readiness y Flyway por separado antes de declarar salud.'
    return
  }
  if($state -in @('Failed','Canceled')){throw 'Runtime no quedó aplicado; revisar operación antes de reintentar'}
  foreach($app in @('gymvip-comms-pilot','gymvip-api-pilot')){
    $ipsJson=& az resource show --resource-group rg-gymvip --resource-type Microsoft.App/containerApps --name $app --api-version 2024-03-01 --query properties.outboundIpAddresses -o json 2>$null
    if($LASTEXITCODE -eq 0 -and $ipsJson){
      if(@($ipsJson | ConvertFrom-Json).Count -gt 16){throw 'Azure devuelve un pool compartido de egreso; no autorizarlo entero. Validar IP observada del piloto o red dedicada presupuestada.'}
      foreach($ip in @($ipsJson | ConvertFrom-Json)){
        if($ip -notmatch '^\d{1,3}(\.\d{1,3}){3}$' -or $allowed.ContainsKey($ip)){continue}
        $rule='aca-'+$ip.Replace('.','-')
        & az postgres flexible-server firewall-rule create --resource-group rg-gymvip --server-name $server --name $rule --start-ip-address $ip --end-ip-address $ip -o none
        if($LASTEXITCODE -ne 0){throw 'No se pudo restringir firewall al egreso de la aplicación'}
        $allowed[$ip]=$true
        Write-Output "PILOT_EGRESS_RULES=$($allowed.Count)"
      }
    }
  }
  Start-Sleep -Seconds 10
}
throw 'Runtime sigue pendiente: consultar el despliegue existente antes de reintentar'
