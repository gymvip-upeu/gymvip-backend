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
  . (Join-Path $PSScriptRoot 'Assert-AzurePilotFirewall.ps1')
  $approved=@('192.0.2.10')
  Assert-AzurePilotFirewall -Rules @([pscustomobject]@{name='aca-fixture';startIpAddress='192.0.2.10';endIpAddress='192.0.2.10'}) -ApprovedAddresses $approved
  foreach($badRule in @(
    [pscustomobject]@{name='broad';startIpAddress='0.0.0.0';endIpAddress='255.255.255.255'},
    [pscustomobject]@{name='azure';startIpAddress='0.0.0.0';endIpAddress='0.0.0.0'},
    [pscustomobject]@{name='unknown';startIpAddress='192.0.2.11';endIpAddress='192.0.2.11'}
  )){
    $rejected=$false
    try { Assert-AzurePilotFirewall -Rules @($badRule) -ApprovedAddresses $approved } catch { $rejected=$true }
    if(!$rejected){throw 'Firewall permitió una regla no aprobada'}
  }
  $manifest=Get-Content (Join-Path $PSScriptRoot 'pilot-egress.approved.json') -Raw | ConvertFrom-Json
  if($manifest.server -ne 'pg-gymvip-pilot-061cddc' -or @($manifest.addresses).Count -ne 161 -or @($manifest.addresses | Sort-Object -Unique).Count -ne 161){throw 'Manifiesto aprobado inconsistente'}
  $env:GYMVIP_PILOT_HOST='gymvip-backend.onrender.com'
  $output=& java (Join-Path $PSScriptRoot 'Verify-AzurePilotDatabase.java') 2>&1 | Out-String
  if($LASTEXITCODE -eq 0 -or $output -notmatch 'Refusing a non-pilot database host'){throw 'El verificador debe rechazar Render antes de conectar'}
  Write-Output 'APROBADO: 10 casos (4 guardas, 4 reglas, manifiesto y verificador), sin conexiones ni secretos'
  $global:LASTEXITCODE=0
} finally {
  foreach($key in $keys){[Environment]::SetEnvironmentVariable($key,$saved[$key],'Process')}
}
