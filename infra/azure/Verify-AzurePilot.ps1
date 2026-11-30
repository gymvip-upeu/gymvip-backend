[CmdletBinding()]
param()
$ErrorActionPreference='Stop'
$repo=Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$state=Get-Content (Join-Path $repo 'target/azure-pilot-foundation-result.json') -Raw | ConvertFrom-Json
if($state.state -ne 'Succeeded' -or $state.outputs.databaseHost.value -notmatch '^pg-gymvip-pilot-[a-f0-9]{7}\.postgres\.database\.azure\.com$'){throw 'Destino piloto no verificado'}
$driver=Join-Path $env:USERPROFILE '.m2/repository/org/postgresql/postgresql/42.7.15/postgresql-42.7.15.jar'
if(!(Test-Path -LiteralPath $driver)){throw 'Falta driver aprobado; no descargar automáticamente'}
$keys=@('GYMVIP_PILOT_HOST','GYMVIP_PILOT_CORE_PASSWORD','GYMVIP_PILOT_COMMS_PASSWORD')
$saved=@{};foreach($key in $keys){$saved[$key]=[Environment]::GetEnvironmentVariable($key,'Process')}
try{
  $env:GYMVIP_PILOT_HOST=$state.outputs.databaseHost.value
  $env:GYMVIP_PILOT_CORE_PASSWORD=& az keyvault secret show --vault-name $state.outputs.vaultName.value --name core-db-password --query value -o tsv
  if($LASTEXITCODE -ne 0){throw 'No se pudo leer credencial core'}
  $env:GYMVIP_PILOT_COMMS_PASSWORD=& az keyvault secret show --vault-name $state.outputs.vaultName.value --name comms-db-password --query value -o tsv
  if($LASTEXITCODE -ne 0){throw 'No se pudo leer credencial comunicaciones'}
  & java --class-path $driver (Join-Path $PSScriptRoot 'Verify-AzurePilotDatabase.java')
  if($LASTEXITCODE -ne 0){throw 'No se acreditó migración, TLS o separación de roles del piloto'}
}finally{foreach($key in $keys){[Environment]::SetEnvironmentVariable($key,$saved[$key],'Process')};$saved.Clear()}
