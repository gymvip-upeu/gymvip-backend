[CmdletBinding()]
param([switch]$AllowSharedPool)
$ErrorActionPreference='Stop'
if(!$AllowSharedPool){throw 'Pool compartido NO autorizado: requiere decisión explícita posterior del propietario; no se consultó ni modificó Azure.'}
. (Join-Path $PSScriptRoot 'Assert-AzurePilotFirewall.ps1')
$repo=Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$target=Join-Path $repo 'target'
$foundation=Get-Content (Join-Path $target 'azure-pilot-foundation-result.json') -Raw | ConvertFrom-Json
$hostName=$foundation.outputs.databaseHost.value
if($foundation.state -ne 'Succeeded' -or $hostName -notmatch '^pg-gymvip-pilot-[a-f0-9]{7}\.postgres\.database\.azure\.com$'){throw 'Destino ajeno al piloto'}
$server=$hostName.Split('.')[0]
$serverRaw=& az postgres flexible-server show -g rg-gymvip -n $server --query '{id:id,state:state}' -o json
if($LASTEXITCODE -ne 0){throw 'Servidor no verificado'}
$serverInfo=$serverRaw | ConvertFrom-Json
$serverId=$serverInfo.id
if($serverId -notlike "*/resourceGroups/rg-gymvip/providers/Microsoft.DBforPostgreSQL/flexibleServers/$server" -or $serverInfo.state -ne 'Ready'){throw 'El servidor piloto debe estar Ready antes de cambiar firewall'}
$addresses=[Collections.Generic.HashSet[string]]::new()
foreach($app in @('gymvip-api-pilot','gymvip-comms-pilot')){
  $raw=& az resource show -g rg-gymvip --resource-type Microsoft.App/containerApps -n $app --api-version 2026-07-01 --query properties.outboundIpAddresses -o json
  if($LASTEXITCODE -ne 0){throw 'No se pudo consultar egreso de la aplicación'}
  foreach($address in @($raw | ConvertFrom-Json)){
    $parsed=$null
    if(![Net.IPAddress]::TryParse($address,[ref]$parsed) -or $parsed.AddressFamily -ne [Net.Sockets.AddressFamily]::InterNetwork -or $address -eq '0.0.0.0'){throw 'Dirección de egreso no admisible'}
    [void]$addresses.Add($address)
  }
}
if($addresses.Count -lt 1 -or $addresses.Count -gt 256){throw 'Pool de egreso fuera del límite revisado; no ampliar automáticamente'}
$approved=Get-Content (Join-Path $PSScriptRoot 'pilot-egress.approved.json') -Raw | ConvertFrom-Json
if($approved.server -ne $server -or $approved.resourceGroup -ne 'rg-gymvip' -or @(Compare-Object @($approved.addresses | Sort-Object) @($addresses | Sort-Object)).Count){throw 'El conjunto de egreso cambió; requiere nueva revisión y autorización, no ampliar automáticamente'}
# Consumption can report a shared SNAT pool, not a dedicated IP. These are exact
# /32 rules from the two approved resources; never 0.0.0.0 or a regional range.
# Database TLS and separate credentials remain mandatory. This is pilot-only.
$existingRaw=& az postgres flexible-server firewall-rule list -g rg-gymvip -s $server -o json
if($LASTEXITCODE -ne 0){throw 'No se pudieron verificar reglas existentes'}
$existingRules=@($existingRaw | ConvertFrom-Json)
Assert-AzurePilotFirewall -Rules $existingRules -ApprovedAddresses @($approved.addresses)
$existing=[Collections.Generic.HashSet[string]]::new()
foreach($rule in $existingRules){[void]$existing.Add($rule.startIpAddress)}
$pending=@($addresses | Where-Object {!$existing.Contains($_)})
$bearer=& az account get-access-token --resource https://management.azure.com/ --query accessToken -o tsv
if($LASTEXITCODE -ne 0 -or !$bearer){throw 'No hay sesión Azure autorizada'}
$client=[Net.Http.HttpClient]::new()
$client.Timeout=[TimeSpan]::FromSeconds(45)
$client.DefaultRequestHeaders.Authorization=[Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer',$bearer)
$bearer=$null
try {
  $operations=[Collections.Generic.List[string]]::new()
  for($offset=0;$offset -lt $pending.Count;$offset+=4){
    $requests=@();$tasks=@()
    foreach($address in @($pending | Select-Object -Skip $offset -First 4)){
      $name='aca-'+$address.Replace('.','-')
      $uri="https://management.azure.com${serverId}/firewallRules/${name}?api-version=2024-08-01"
      $body=@{properties=@{startIpAddress=$address;endIpAddress=$address}} | ConvertTo-Json -Compress
      $request=[Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::Put,$uri)
      $request.Content=[Net.Http.StringContent]::new($body,[Text.Encoding]::UTF8,'application/json')
      $requests+=$request;$tasks+=$client.SendAsync($request)
    }
    try {
      foreach($task in $tasks){
        $response=$task.GetAwaiter().GetResult()
        try{
          if(!$response.IsSuccessStatusCode){throw "Firewall rechazado: HTTP $([int]$response.StatusCode); no imprimir respuesta ni token"}
          if($response.Headers.Contains('Azure-AsyncOperation')){
            $operation=@($response.Headers.GetValues('Azure-AsyncOperation'))[0]
            if(([uri]$operation).Host -ne 'management.azure.com'){throw 'Endpoint de seguimiento no admitido'}
            $operations.Add($operation)
          }
        }finally{$response.Dispose()}
      }
    } finally {foreach($request in $requests){$request.Dispose()}}
    Write-Output "PILOT_EGRESS_SUBMITTED=$([Math]::Min($offset+4,$pending.Count))/$($pending.Count)"
  }
  @($operations) | ConvertTo-Json | Set-Content (Join-Path $target 'azure-pilot-egress-operations.json')
  for($poll=0;$poll -lt 90 -and $operations.Count -gt 0;$poll++){
    for($index=$operations.Count-1;$index -ge 0;$index--){
      $statusResponse=$client.GetAsync($operations[$index]).GetAwaiter().GetResult()
      try{
        if(!$statusResponse.IsSuccessStatusCode){throw 'No se pudo verificar operación de firewall'}
        $status=$statusResponse.Content.ReadAsStringAsync().GetAwaiter().GetResult() | ConvertFrom-Json
        if($status.status -eq 'Succeeded'){$operations.RemoveAt($index)}
        elseif($status.status -in @('Failed','Canceled')){throw "La operación de firewall terminó sin aplicar: $($status.error.code)"}
      }finally{$statusResponse.Dispose()}
    }
    Write-Output "PILOT_EGRESS_PENDING_OPERATIONS=$($operations.Count)"
    if($operations.Count -gt 0){Start-Sleep -Seconds 2}
  }
  if($operations.Count -gt 0){throw 'Firewall sigue pendiente; consultar operaciones guardadas antes de reintentar'}
  $verifiedRaw=& az postgres flexible-server firewall-rule list -g rg-gymvip -s $server -o json
  if($LASTEXITCODE -ne 0){throw 'No se pudo verificar firewall aplicado'}
  Assert-AzurePilotFirewall -Rules @($verifiedRaw | ConvertFrom-Json) -ApprovedAddresses @($approved.addresses)
  $verified=@($verifiedRaw | ConvertFrom-Json | Where-Object {$_.startIpAddress -eq $_.endIpAddress} | ForEach-Object {$_.startIpAddress})
  if(@($addresses | Where-Object {$_ -notin $verified}).Count){throw 'Azure aceptó peticiones pero faltan reglas; no declarar aplicado'}
  Write-Output "PILOT_VERIFIED_EGRESS_ADDRESSES=$($addresses.Count); shared-pool=true; no-open-range=true"
} finally {$client.DefaultRequestHeaders.Authorization=$null;$client.Dispose();$bearer=$null}
