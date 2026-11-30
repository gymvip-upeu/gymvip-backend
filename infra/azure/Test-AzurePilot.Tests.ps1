$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$false
$keys=@('GYMVIP_PILOT_HOST','GYMVIP_PILOT_OWNER_PASSWORD','GYMVIP_PILOT_CORE_PASSWORD','GYMVIP_PILOT_COMMS_PASSWORD')
$saved=@{}
foreach($key in $keys){$saved[$key]=[Environment]::GetEnvironmentVariable($key,'Process');[Environment]::SetEnvironmentVariable($key,$null,'Process')}
$source=Join-Path $PSScriptRoot 'PilotDatabaseProvisioner.java'
try {
  foreach($hostName in @('gymvip-backend.onrender.com','production.postgres.database.azure.com')){
    $env:GYMVIP_PILOT_HOST=$hostName
    $output=& java $source 2>&1 | Out-String
    if($LASTEXITCODE -eq 0 -or $output -notmatch 'Refusing a non-pilot database host'){throw 'El provisionador no rechazó un destino ajeno antes de pedir credenciales'}
    Write-Output 'APROBADO: destino ajeno rechazado antes de conexión'
  }
  $env:GYMVIP_PILOT_HOST='pg-gymvip-pilot-abcdef0.postgres.database.azure.com'
  $output=& java $source 2>&1 | Out-String
  if($LASTEXITCODE -eq 0 -or $output -notmatch 'Missing GYMVIP_PILOT_OWNER_PASSWORD'){throw 'El provisionador debe exigir credenciales antes de conectar'}
  Write-Output 'APROBADO: piloto exige credenciales; no se abrió conexión'
  $blocked=$false
  try { & (Join-Path $PSScriptRoot 'Set-AzurePilotEgress.ps1') } catch { $blocked=$_.Exception.Message -like 'Pool compartido NO autorizado:*' }
  if(!$blocked){throw 'El pool compartido debe rechazarse antes de consultar Azure'}
  Write-Output 'APROBADO: 4 guardas, sin Azure/DB/proveedores ni secretos'
  $global:LASTEXITCODE=0
} finally {
  foreach($key in $keys){[Environment]::SetEnvironmentVariable($key,$saved[$key],'Process')}
}
