[CmdletBinding()]
param([Parameter(Mandatory)][string]$ParametersPath, [switch]$Compile)
$ErrorActionPreference='Stop'
$data=Get-Content -LiteralPath $ParametersPath -Raw | ConvertFrom-Json
if(!$data.parameters){throw 'El archivo debe tener un objeto parameters de ARM.'}
function Value([string]$Name){$field=$data.parameters.PSObject.Properties[$Name];if($field){return $field.Value.value};return $null}
foreach($name in 'environment','containerEnvironmentId','registryServer','identityId','coreImage','commsImage','coreSecretUrls','commsSecretUrls','commsPrivateUrl','allowedOrigins','staticLocation','staticPrefix'){
 $value=Value $name;if($null -eq $value -or [string]::IsNullOrWhiteSpace([string]$value)){throw "Falta el parámetro $name"}
}
if((Value 'environment') -notin 'staging','production'){throw 'environment debe ser staging o production'}
foreach($name in 'coreImage','commsImage'){if((Value $name) -notmatch '@sha256:[a-fA-F0-9]{64}$'){throw "$name debe indicar una imagen aprobada por digest SHA-256"}}
foreach($name in 'coreSecretUrls','commsSecretUrls'){
 $map=Value $name
 foreach($property in $map.PSObject.Properties){
  $uri=$null
  if(![Uri]::TryCreate([string]$property.Value,[UriKind]::Absolute,[ref]$uri) -or $uri.Scheme -ne 'https' -or $uri.UserInfo -or $uri.Host -notmatch '\.vault\.azure\.net$' -or $uri.AbsolutePath -notmatch '^/secrets/[^/]+'){throw "$name debe contener URI de Key Vault, nunca valores de secretos"}
 }
}
foreach($name in 'allowedOrigins','publicAllowedOrigins'){
 $origins=Value $name;if(!$origins){continue}
 foreach($origin in ([string]$origins).Split(',')){
  $uri=$null
  if($origin.Contains('*') -or ![Uri]::TryCreate($origin.Trim(),[UriKind]::Absolute,[ref]$uri) -or $uri.Scheme -ne 'https' -or $uri.UserInfo -or $uri.AbsolutePath -ne '/'){throw "$name requiere orígenes HTTPS exactos, sin comodines ni rutas"}
 }
}
$internalUri=$null
if(![Uri]::TryCreate([string](Value 'commsPrivateUrl'),[UriKind]::Absolute,[ref]$internalUri) -or $internalUri.Scheme -ne 'https' -or $internalUri.UserInfo){throw 'commsPrivateUrl requiere HTTPS sin credenciales'}
foreach($name in 'coreImage','commsImage'){if(!(Value $name).StartsWith(([string](Value 'registryServer'))+'/')){throw "$name debe pertenecer al registro configurado"}}
$core=Value 'coreSecretUrls';$comms=Value 'commsSecretUrls'
foreach($key in 'DB_JDBC_URL','DB_USERNAME','DB_PASSWORD','JWT_SECRET','COMMS_SERVICE_TOKEN'){if(!$core.PSObject.Properties[$key]){throw "Falta la referencia coreSecretUrls.$key"}}
foreach($key in 'COMMS_DB_URL','COMMS_DB_USERNAME','COMMS_DB_PASSWORD','COMMS_SERVICE_TOKEN'){if(!$comms.PSObject.Properties[$key]){throw "Falta la referencia commsSecretUrls.$key"}}
if($core.COMMS_SERVICE_TOKEN -ne $comms.COMMS_SERVICE_TOKEN){throw 'Los dos servicios deben referenciar el mismo token interno de Key Vault'}
if((Value 'commsMode') -eq 'production'){
 foreach($key in 'WHATSAPP_PHONE_ID','WHATSAPP_ACCESS_TOKEN','WHATSAPP_APP_SECRET','WHATSAPP_WEBHOOK_VERIFY_TOKEN'){if(!$comms.PSObject.Properties[$key]){throw "Falta la referencia de producción $key"}}
}
if((Value 'emailMode') -eq 'production'){
 if((Value 'emailProvider') -ne 'resend' -or (Value 'emailFrom') -notmatch '^[^@\s]+@[^@\s]+\.[^@\s]+$' -or !$comms.PSObject.Properties['RESEND_API_KEY']){throw 'Correo de producción requiere proveedor resend, remitente verificado y referencia a RESEND_API_KEY'}
}
if($Compile){
 $repoRoot=Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
 $output=Join-Path $repoRoot 'target'
 New-Item -ItemType Directory -Force -Path $output | Out-Null
 foreach($template in 'main','network','database','monitoring'){
  & az bicep build --file (Join-Path $PSScriptRoot "$template.bicep") --outfile (Join-Path $output "azure-$template-validated.json")
  if($LASTEXITCODE -ne 0){throw "No se pudo compilar $template.bicep"}
 }
}
Write-Output 'APROBADO: validación local de parámetros. No se han creado ni desplegado recursos Azure. Requiere comprobar presupuesto, identidades, red, gateway, secretos e imágenes reales antes de aplicar.'
