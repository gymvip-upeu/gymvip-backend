function Get-PilotPortalCors {
  param([object]$App)
  if($App.name -ne 'gymvip-api-pilot' -or $App.properties.configuration.ingress.fqdn -cne 'gymvip-api-pilot.salmonwave-b60d55e2.westus.azurecontainerapps.io'){
    throw 'Portal permitido solo en el host HTTPS existente de la API piloto'
  }
  return 'https://gymvip-frontend.vercel.app,https://gymvip-api-pilot.salmonwave-b60d55e2.westus.azurecontainerapps.io'
}
function Assert-PilotUpdate {
  param([object]$App,[string]$Service,[string]$Image,[string]$SourceSha,[switch]$AllowPublicApi,[switch]$AllowPortalOrigin)
  if($Service -notin @('core','comms')){throw 'Servicio desconocido'}
  if($AllowPortalOrigin -and ($Service -ne 'core' -or !$AllowPublicApi)){throw 'Portal requiere API publica autorizada'}
  if($SourceSha -cnotmatch '^[a-f0-9]{40}$'){throw 'Se exige SHA completo'}
  $name=if($Service -eq 'core'){'gymvip-api-pilot'}else{'gymvip-comms-pilot'}
  $repository=if($Service -eq 'core'){'gymvip-backend'}else{'gymvip-comunicaciones'}
  if($Image -cnotmatch "^gymvippilot061cddc\.azurecr\.io/$repository@sha256:[a-f0-9]{64}$"){throw 'Imagen fuera del registro/repositorio piloto o sin digest'}
  $prefix='/subscriptions/061cddc6-f259-4a36-a20d-fc0cbda8d8c8/resourceGroups/rg-gymvip/providers/Microsoft.App'
  if($App.name -ne $name -or $App.id -ne "$prefix/containerApps/$name"){throw 'Aplicacion fuera del piloto'}
  $p=$App.properties
  if($p.provisioningState -ne 'Succeeded' -or $p.managedEnvironmentId -ne "$prefix/managedEnvironments/env-gymvip"){throw 'Entorno no verificado o actualizacion en curso'}
  if($p.template.scale.minReplicas -ne 0 -or $p.template.scale.maxReplicas -ne 1){throw 'Escala fuera del presupuesto piloto'}
  if(@($p.template.containers).Count -ne 1){throw 'Topologia no revisada'}
  $ingress=$p.configuration.ingress
  if($ingress.allowInsecure -ne $false){throw 'TLS de ingreso obligatorio'}
  if($Service -eq 'comms' -and $ingress.external -ne $false){throw 'Comunicaciones debe seguir interno'}
  if($Service -eq 'core' -and ($ingress.external -ne $true -or (@($ingress.ipSecurityRestrictions).Count -lt 1 -and !$AllowPublicApi))){throw 'API sin restriccion IP'}
  $envMap=@{};foreach($entry in $p.template.containers[0].env){$envMap[$entry.name]=$entry}
  if($AllowPublicApi){
    if($Service -ne 'core'){throw 'Acceso publico autorizado solo para la API'}
    $allowedCors=@('https://gymvip-frontend.vercel.app')
    if($AllowPortalOrigin){$allowedCors+=Get-PilotPortalCors -App $App}
    if($envMap['CORS_ALLOWED_ORIGINS'].value -cnotin $allowedCors -or
       $envMap['CORS_PUBLIC_ALLOWED_ORIGINS'].value -cne 'https://gymvip.vercel.app'){throw 'API publica exige los origenes Vercel exactos'}
  }
  if(!$envMap.ContainsKey('COMMS_SERVICE_TOKEN') -or !$envMap['COMMS_SERVICE_TOKEN'].secretRef){throw 'Token interno debe ser secretRef'}
  if($Service -eq 'core'){
    if($envMap['CULQI_LIVE_ENABLED'].value -ne 'false'){throw 'Pagos reales no autorizados'}
    if($envMap['APP_COMMS_URL'].value -notmatch '^https://gymvip-comms-pilot\.internal\.[a-z0-9.-]+\.azurecontainerapps\.io$'){throw 'Destino interno no verificado'}
  }else{
    foreach($key in @('COMMS_MODE','EMAIL_MODE')){if($envMap[$key].value -ne 'simulation'){throw 'Solo simulacion autorizada'}}
  }
  return [pscustomobject]@{service=$Service;app=$name;previousImage=$p.template.containers[0].image;nextImage=$Image;sourceSha=$SourceSha;apply=$false}
}

function New-PilotImagePatch {
  param([object]$App,[string]$Image,[string]$SourceSha,[switch]$AllowPortalOrigin)
  $template=$App.properties.template|ConvertTo-Json -Depth 40|ConvertFrom-Json
  $template.containers[0].image=$Image
  $template|Add-Member -NotePropertyName revisionSuffix -NotePropertyValue "v4-$($SourceSha.Substring(0,12))" -Force
  $revisionEnv=@($template.containers[0].env|Where-Object name -ne 'APP_GIT_COMMIT')
  $template.containers[0].env=$revisionEnv+@([pscustomobject]@{name='APP_GIT_COMMIT';value=$SourceSha})
  if($AllowPortalOrigin){
    $portalCors=Get-PilotPortalCors -App $App
    $cors=@($template.containers[0].env|Where-Object name -eq 'CORS_ALLOWED_ORIGINS')
    if($cors.Count -ne 1 -or $cors[0].secretRef -or $cors[0].value -cnotin @('https://gymvip-frontend.vercel.app',$portalCors)){
      throw 'CORS actual no verificado para agregar portal'
    }
    $cors[0].value=$portalCors
  }
  return @{properties=@{template=$template}}
}
