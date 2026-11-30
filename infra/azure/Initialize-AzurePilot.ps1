[CmdletBinding()]
param([string]$VaultName='', [switch]$ProvisionDatabase)
$ErrorActionPreference='Stop'
$repo=Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$target=Join-Path $repo 'target'
$state=Get-Content (Join-Path $target 'azure-pilot-foundation-result.json') -Raw | ConvertFrom-Json
if(!$VaultName){$VaultName=$state.outputs.vaultName.value}
if($state.state -ne 'Succeeded' -or $VaultName -ne $state.outputs.vaultName.value){throw 'La fundación del piloto no está verificada'}
$dbHost=$state.outputs.databaseHost.value
if($dbHost -notmatch '^pg-gymvip-pilot-[a-f0-9]{7}\.postgres\.database\.azure\.com$'){throw 'Destino de base de datos no autorizado para este piloto'}
$secretFile=Join-Path $target 'azure-pilot-secret.tmp'
$owner=[Security.Principal.WindowsIdentity]::GetCurrent().Name
$values=@{}
function RandomSecret { 'Gv1!'+[Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(48)) }
try {
  foreach($name in @('owner-password','core-db-password','comms-db-password','core-jwt-secret','service-token','pilot-bootstrap-password','core-db-user','comms-db-user','core-jdbc-url','comms-jdbc-url')){
    $value=& az keyvault secret show --vault-name $VaultName --name $name --query value -o tsv 2>$null
    if($LASTEXITCODE -ne 0 -or [string]::IsNullOrEmpty($value)){
      $value=switch($name){
        'owner-password' { $secure=Import-Clixml (Join-Path $target 'azure-pilot-admin.dpapi.xml'); [Net.NetworkCredential]::new('', $secure).Password }
        'core-db-user' { 'gymvip_pilot_core' }
        'comms-db-user' { 'gymvip_pilot_comms' }
        'core-jdbc-url' { "jdbc:postgresql://${dbHost}:5432/gymvip_pilot_core?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory" }
        'comms-jdbc-url' { "jdbc:postgresql://${dbHost}:5432/gymvip_pilot_comms?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory" }
        default { RandomSecret }
      }
      [IO.File]::WriteAllText($secretFile,[string]$value)
      & icacls $secretFile /inheritance:r /grant:r "${owner}:(F)" 'SYSTEM:(F)' | Out-Null
      $secretId=& az keyvault secret set --vault-name $VaultName --name $name --file $secretFile --encoding utf-8 --query id -o tsv
      if($LASTEXITCODE -ne 0 -or !$secretId){throw "No se pudo guardar la referencia $name"}
    }
    $values[$name]=[string]$value
    Write-Host "KEYVAULT_READY=$name"
  }
  if($ProvisionDatabase){
    $driver=Join-Path $env:USERPROFILE '.m2/repository/org/postgresql/postgresql/42.7.15/postgresql-42.7.15.jar'
    if(!(Test-Path -LiteralPath $driver)){throw 'Falta el driver PostgreSQL ya aprobado; no se descargará automáticamente'}
    $env:GYMVIP_PILOT_HOST=$dbHost
    $env:GYMVIP_PILOT_OWNER_PASSWORD=$values['owner-password']
    $env:GYMVIP_PILOT_CORE_PASSWORD=$values['core-db-password']
    $env:GYMVIP_PILOT_COMMS_PASSWORD=$values['comms-db-password']
    & java --class-path $driver (Join-Path $PSScriptRoot 'PilotDatabaseProvisioner.java')
    if($LASTEXITCODE -ne 0){throw 'Falló la provisión aislada de bases del piloto'}
  }
  # Remove the temporary plaintext ARM parameters after vault storage is verified.
  $parameterFile=Join-Path $target 'azure-pilot-foundation.parameters.json'
  if(Test-Path -LiteralPath $parameterFile){Remove-Item -LiteralPath $parameterFile}
} finally {
  if(Test-Path -LiteralPath $secretFile){Remove-Item -LiteralPath $secretFile}
  foreach($name in @('GYMVIP_PILOT_HOST','GYMVIP_PILOT_OWNER_PASSWORD','GYMVIP_PILOT_CORE_PASSWORD','GYMVIP_PILOT_COMMS_PASSWORD')){[Environment]::SetEnvironmentVariable($name,$null,'Process')}
  $values.Clear();$value=$null;$secure=$null
}
