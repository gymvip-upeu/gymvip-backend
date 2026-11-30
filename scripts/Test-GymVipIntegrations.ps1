[CmdletBinding()]
param(
 [string]$BackendEnvPath=(Join-Path (Split-Path $PSScriptRoot -Parent) '.env'),
 [string]$CommunicationsEnvPath=(Join-Path (Split-Path (Split-Path $PSScriptRoot -Parent) -Parent) 'gymvip-comunicaciones/.env'),
 [switch]$PublicChecks,
 [string]$BackendBaseUrl='https://gymvip-backend.onrender.com',
 [string]$CommunicationsBaseUrl,
 [Security.SecureString]$SessionToken
)
$ErrorActionPreference='Stop'
function Read-GymVipEnvironment([string]$Path){
 $values=@{};if(!(Test-Path -LiteralPath $Path)){return $values}
 foreach($line in Get-Content -LiteralPath $Path){
  if($line -match '^\s*(?:export\s+)?([A-Z][A-Z0-9_]*)\s*=\s*(.*)$'){
   $key=$matches[1];$value=$matches[2].Trim()
   if($value.Length -ge 2 -and (($value.StartsWith('"') -and $value.EndsWith('"')) -or ($value.StartsWith("'") -and $value.EndsWith("'")))){$value=$value.Substring(1,$value.Length-2)}
   $values[$key]=$value
  }
 };return $values
}
function Test-GymVipValue([hashtable]$Values,[string]$Key){
 $value=[string]$Values[$Key]
 return ![string]::IsNullOrWhiteSpace($value) -and $value -notmatch 'tu[-_]dominio|your[-_]domain' -and $value -notmatch '^(?:CAMBIAR|YOUR_|TU_|<|\$\{)|(?:placeholder|\.\.\.|tu[-_]dominio|your[-_]domain)|^(?:gymvip-internal-token-2026|gymvip_meta_webhook_token_2026)$'
}
function New-GymVipPrerequisite([string]$Name,[hashtable]$Values,[string[]]$Keys,[string]$Test){
 $missing=@($Keys|Where-Object {!(Test-GymVipValue $Values $_)})
 return [pscustomobject]@{Name=$Name;State=$(if($missing.Count){'FALTANTE'}else{'PENDIENTE_VERIFICACION'});Missing=$missing;RequiredTest=$Test}
}
function Get-GymVipIntegrationPrerequisites([hashtable]$Core,[hashtable]$Comms){
 $url=if(Test-GymVipValue $Core 'APP_COMMS_URL'){$Core.APP_COMMS_URL}else{$Core.COMMS_SERVICE_URL}
 $token=if(Test-GymVipValue $Core 'COMMS_SERVICE_TOKEN'){$Core.COMMS_SERVICE_TOKEN}else{$Core.APP_COMMS_TOKEN}
 $bridge=New-GymVipPrerequisite 'Puente de comunicaciones' @{APP_COMMS_URL=$url;CORE_TOKEN=$token;COMMS_SERVICE_TOKEN=$Comms.COMMS_SERVICE_TOKEN} @('APP_COMMS_URL','CORE_TOKEN','COMMS_SERVICE_TOKEN') 'GET autenticado de canales desde backend'
 if($bridge.State -eq 'PENDIENTE_VERIFICACION'){
  $uri=$null
  if(![Uri]::TryCreate($url,[UriKind]::Absolute,[ref]$uri) -or $uri.Scheme -ne 'https' -or $uri.UserInfo -or $token -cne $Comms.COMMS_SERVICE_TOKEN){$bridge.State='INCOHERENTE'}
 };$bridge
 $email=New-GymVipPrerequisite 'Correo' $Comms @('RESEND_API_KEY','EMAIL_FROM') 'Dominio verificado y recepción del código/enlace en destinatario autorizado'
 $emailMode=if($Comms.EMAIL_MODE){$Comms.EMAIL_MODE}else{$Comms.COMMS_MODE}
 if($emailMode -ne 'production' -or $Comms.EMAIL_PROVIDER -ne 'resend'){$email.State='SIMULACION'};$email
 $wa=New-GymVipPrerequisite 'WhatsApp' $Comms @('WHATSAPP_PHONE_ID','WHATSAPP_ACCESS_TOKEN','WHATSAPP_APP_SECRET','WHATSAPP_WEBHOOK_VERIFY_TOKEN') 'Número y plantilla aprobados, callback verificado y entrega al destinatario autorizado'
 if($Comms.WHATSAPP_ENABLED -eq 'false'){$wa.State='DESHABILITADO'}elseif($Comms.COMMS_MODE -ne 'production' -or ($Comms.WHATSAPP_PROVIDER -and $Comms.WHATSAPP_PROVIDER -ne 'meta')){$wa.State='SIMULACION'};$wa
 $payment=New-GymVipPrerequisite 'Culqi' $Core @('CULQI_SECRET_KEY') 'Pago sandbox, webhook verificado, idempotencia y conciliación financiera'
 if($payment.State -eq 'PENDIENTE_VERIFICACION' -and $Core.CULQI_SECRET_KEY -notmatch '^sk_(test|live)_'){$payment.State='INCOHERENTE'}
 if($payment.State -eq 'PENDIENTE_VERIFICACION' -and $Core.CULQI_SECRET_KEY.StartsWith('sk_live_') -and $Core.CULQI_LIVE_ENABLED -ne 'true'){$payment.State='DESHABILITADO'};$payment
 New-GymVipPrerequisite 'FCM' $Core @('FIREBASE_PROJECT_ID','FIREBASE_SERVICE_ACCOUNT_BASE64') 'Mismo proyecto en Android, permiso y push recibido en dispositivo físico'
 New-GymVipPrerequisite 'ApiPeruDev DNI/RUC' $Core @('APIPERUDEV_TOKEN') 'Consulta autorizada con cuota y documento/RUC permitido'
 New-GymVipPrerequisite 'Sentry backend' $Core @('SENTRY_DSN') 'Evento controlado visible y saneado en el proyecto correcto'
}
function Assert-GymVipHttps([string]$BaseUrl){
 $uri=$null
 if(![Uri]::TryCreate($BaseUrl,[UriKind]::Absolute,[ref]$uri) -or $uri.Scheme -ne 'https' -or $uri.UserInfo -or $uri.Query -or $uri.Fragment){throw 'Indica una URL HTTPS de servicio confiable sin credenciales, query ni fragmento.'}
 return $BaseUrl.TrimEnd('/')
}
function Invoke-GymVipSafeGet([string]$Url,[hashtable]$Headers=@{}){
 try{return @{Success=$true;Data=(Invoke-RestMethod -Uri $Url -Method Get -Headers $Headers -TimeoutSec 55)}}
 catch{return @{Success=$false;Data=$null}}
}
if($MyInvocation.InvocationName -ne '.'){
 $core=Read-GymVipEnvironment $BackendEnvPath;$comms=Read-GymVipEnvironment $CommunicationsEnvPath
 Get-GymVipIntegrationPrerequisites $core $comms
 if($PublicChecks){
  $base=Assert-GymVipHttps $BackendBaseUrl
  $health=Invoke-GymVipSafeGet "$base/api/v1/health/readiness"
  [pscustomobject]@{Name='Render/backend';State=$(if($health.Success -and $health.Data.status -eq 'UP' -and $health.Data.database -eq 'UP'){'APROBADO'}else{'NO_VERIFICADO'});Revision=$(if($health.Success){$health.Data.revision}else{''})}
  if($SessionToken){
   $pointer=[Runtime.InteropServices.Marshal]::SecureStringToBSTR($SessionToken)
   try{
    $headers=@{Authorization=('Bearer '+[Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer))}
    $status=Invoke-GymVipSafeGet "$base/api/v1/system/status" $headers
    $version=if($status.Success -and $status.Data.database.engine -match '\(Flyway V([0-9]+)\)'){[int]$matches[1]}else{0}
    [pscustomobject]@{Name='Flyway desplegado';State=$(if($version -ge 53){'APROBADO'}else{'NO_VERIFICADO'});SchemaVersion=$version}
   }finally{$headers=$null;[Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer)}
  }else{[pscustomobject]@{Name='Flyway desplegado';State='NO_EJECUTADO';RequiredTest='Consultar Integraciones como SUPER_ADMIN: PostgreSQL debe indicar Flyway V53 o posterior'}}
  if($CommunicationsBaseUrl){
   $commsBase=Assert-GymVipHttps $CommunicationsBaseUrl
   if(Test-GymVipValue $comms 'COMMS_SERVICE_TOKEN'){
    $channelStatus=Invoke-GymVipSafeGet "$commsBase/api/v1/channels/status" @{'X-Service-Key'=$comms.COMMS_SERVICE_TOKEN}
    foreach($name in 'email','whatsapp'){
     $channel=if($channelStatus.Success){$channelStatus.Data.channels.$name}else{$null}
     [pscustomobject]@{Name="Canal remoto $name";State=$(if($channel -and $channel.configurationComplete -and $channel.effectiveMode -eq 'REAL'){'CONFIGURADO_REMOTO_NO_ENTREGA_VERIFICADA'}elseif($channel -and $channel.effectiveMode -eq 'SIMULATION'){'SIMULACION'}else{'NO_VERIFICADO'})}
    }
   }else{[pscustomobject]@{Name='Canales remotos';State='NO_EJECUTADO';RequiredTest='Configurar token interno privado antes de consultar canales'}}
  }
 }
 Write-Information -InformationAction Continue 'Solo configuración local y GET opcionales: no se enviaron mensajes, consultas documentarias ni cobros. Configuración local no certifica Render ni entrega real. No compartas archivos .env ni tokens.'
}
