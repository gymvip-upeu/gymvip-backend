[CmdletBinding()]
param([switch]$Compile)
$ErrorActionPreference='Stop'
$repoRoot=Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$fixturePath=Join-Path $repoRoot 'target/azure-readiness-fixture.json'
New-Item -ItemType Directory -Force (Split-Path $fixturePath -Parent) | Out-Null
$reference='https://example-vault.vault.azure.net/secrets/'
$core=@{};foreach($key in 'DB_JDBC_URL','DB_USERNAME','DB_PASSWORD','JWT_SECRET','COMMS_SERVICE_TOKEN'){$core[$key]=$reference+$key.Replace('_','-')}
$comms=@{};foreach($key in 'COMMS_DB_URL','COMMS_DB_USERNAME','COMMS_DB_PASSWORD','COMMS_SERVICE_TOKEN'){$comms[$key]=$reference+$key.Replace('_','-')}
$values=@{environment='staging';containerEnvironmentId='/subscriptions/example/resourceGroups/example/providers/Microsoft.App/managedEnvironments/example';registryServer='example.azurecr.io';identityId='/subscriptions/example/resourceGroups/example/providers/Microsoft.ManagedIdentity/userAssignedIdentities/example';coreImage=('example.azurecr.io/core@sha256:'+('0'*64));commsImage=('example.azurecr.io/comms@sha256:'+('1'*64));coreSecretUrls=$core;commsSecretUrls=$comms;commsPrivateUrl='https://comms.internal.example.test';allowedOrigins='https://portal.example.test';staticLocation='eastus2';staticPrefix='example';emailMode='simulation';commsMode='simulation'}
$parameters=@{};foreach($key in $values.Keys){$parameters[$key]=@{value=$values[$key]}}
$fixture=@{parameters=$parameters}
$fixture | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $fixturePath
& "$PSScriptRoot/Test-AzureReadiness.ps1" -ParametersPath $fixturePath -Compile:$Compile
function Reject([scriptblock]$Mutation,[string]$Label){
 $case=$fixture | ConvertTo-Json -Depth 12 | ConvertFrom-Json
 & $Mutation $case
 $case | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath $fixturePath
 $rejected=$false
 try {& "$PSScriptRoot/Test-AzureReadiness.ps1" -ParametersPath $fixturePath | Out-Null}catch{$rejected=$true}
 if(!$rejected){throw "FALLIDO: $Label no se rechazó"}
 Write-Output "APROBADO: rechazo de $Label"
}
Reject {param($case) $case.parameters.coreSecretUrls.value.DB_PASSWORD='literal-not-a-secret-reference'} 'valor literal en secretos'
Reject {param($case) $case.parameters.emailMode.value='production'} 'correo productivo sin proveedor y remitente'
Reject {param($case) $case.parameters.commsMode.value='production'} 'WhatsApp productivo sin referencias'
Reject {param($case) $case.parameters.allowedOrigins.value='https://*.example.test'} 'CORS con comodín'
Reject {param($case) $case.parameters.coreImage.value='example.azurecr.io/core:latest'} 'imagen mutable sin digest'
Reject {param($case) $case.parameters.commsPrivateUrl.value='http://comms.example.test'} 'canal interno sin TLS'
Write-Output 'APROBADO: 1 configuración sintética válida y 6 rechazos. Solo archivos locales, sin despliegues ni cargos.'
