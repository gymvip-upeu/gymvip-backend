[CmdletBinding()]
param()
$ErrorActionPreference='Stop'
. "$PSScriptRoot/Test-GymVipIntegrations.ps1"
function Assert([bool]$Condition,[string]$Message){if(!$Condition){throw "FALLIDO: $Message"}}
$empty=@(Get-GymVipIntegrationPrerequisites @{} @{})
Assert (($empty|Where-Object Name -eq 'Puente de comunicaciones').State -eq 'FALTANTE') 'no declarar puente sin URL y token'
$core=@{APP_COMMS_URL='https://comms.test';COMMS_SERVICE_TOKEN='synthetic-private-value-one';CULQI_SECRET_KEY='sk_test_synthetic';FIREBASE_PROJECT_ID='synthetic-project';FIREBASE_SERVICE_ACCOUNT_BASE64='synthetic-credential';APIPERUDEV_TOKEN='synthetic-api-token';SENTRY_DSN='https://public@telemetry.test/1'}
$comms=@{COMMS_SERVICE_TOKEN='synthetic-private-value-one';COMMS_MODE='production';WHATSAPP_PROVIDER='meta';WHATSAPP_ENABLED='true';WHATSAPP_PHONE_ID='synthetic-id';WHATSAPP_ACCESS_TOKEN='synthetic-wa-token';WHATSAPP_APP_SECRET='synthetic-app-secret';WHATSAPP_WEBHOOK_VERIFY_TOKEN='synthetic-verification';EMAIL_MODE='production';EMAIL_PROVIDER='resend';EMAIL_FROM='sender@verified.test';RESEND_API_KEY='synthetic-resend-key'}
$ready=@(Get-GymVipIntegrationPrerequisites $core $comms)
Assert (@($ready|Where-Object State -eq 'PENDIENTE_VERIFICACION').Count -eq 7) 'presencia completa no equivale a entrega ni pago aprobado'
$serialized=$ready|ConvertTo-Json -Depth 8
foreach($privateValue in @($core.Values)+@($comms.Values)){if(([string]$privateValue).Length -gt 10){Assert (!$serialized.Contains([string]$privateValue)) 'no exponer valores privados en el informe'}}
$comms.COMMS_SERVICE_TOKEN='different-synthetic-value'
Assert (((Get-GymVipIntegrationPrerequisites $core $comms)|Where-Object Name -eq 'Puente de comunicaciones').State -eq 'INCOHERENTE') 'rechazar token diferente entre servicios'
$comms.COMMS_SERVICE_TOKEN=$core.COMMS_SERVICE_TOKEN;$comms.EMAIL_MODE='simulation'
Assert (((Get-GymVipIntegrationPrerequisites $core $comms)|Where-Object Name -eq 'Correo').State -eq 'SIMULACION') 'simulación con clave no equivale a producción'
$core.APP_COMMS_URL='http://public-service.test'
Assert (((Get-GymVipIntegrationPrerequisites $core $comms)|Where-Object Name -eq 'Puente de comunicaciones').State -eq 'INCOHERENTE') 'no enviar token a puente sin HTTPS'
$core.CULQI_SECRET_KEY='malformed-key'
Assert (((Get-GymVipIntegrationPrerequisites $core $comms)|Where-Object Name -eq 'Culqi').State -eq 'INCOHERENTE') 'rechazar formato de clave Culqi incompatible'
$core.APP_COMMS_URL='https://comms.test';$core.COMMS_SERVICE_TOKEN='gymvip-internal-token-2026';$comms.COMMS_SERVICE_TOKEN=$core.COMMS_SERVICE_TOKEN
Assert (((Get-GymVipIntegrationPrerequisites $core $comms)|Where-Object Name -eq 'Puente de comunicaciones').State -eq 'FALTANTE') 'no aceptar el token interno de ejemplo'
$comms.EMAIL_MODE='production'
$comms.EMAIL_FROM='avisos@avisos.TU-DOMINIO.com'
Assert (((Get-GymVipIntegrationPrerequisites $core $comms)|Where-Object Name -eq 'Correo').State -eq 'FALTANTE') 'no aceptar el dominio remitente de ejemplo'
Write-Output 'APROBADO: 9 comprobaciones de prerrequisitos y privacidad; cero peticiones externas, envíos o cobros.'
