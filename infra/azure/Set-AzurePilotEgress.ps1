[CmdletBinding()]
param([switch]$AllowSharedPool)
$ErrorActionPreference='Stop'
if(!$AllowSharedPool){throw 'Pool compartido NO autorizado: requiere decisión explícita posterior del propietario; no se consultó ni modificó Azure.'}
$repo=Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$target=Join-Path $repo 'target'
$foundation=Get-Content (Join-Path $target 'azure-pilot-foundation-result.json') -Raw | ConvertFrom-Json
$hostName=$foundation.outputs.databaseHost.value
if($foundation.state -ne 'Succeeded' -or $hostName -notmatch '^pg-gymvip-pilot-[a-f0-9]{7}\.postgres\.database\.azure\.com$'){throw 'Destino ajeno al piloto'}
$server=$hostName.Split('.')[0]
$serverId=& az postgres flexible-server show -g rg-gymvip -n $server --query id -o tsv
if($LASTEXITCODE -ne 0 -or $serverId -notlike "*/resourceGroups/rg-gymvip/providers/Microsoft.DBforPostgreSQL/flexibleServers/$server"){throw 'Servidor no verificado'}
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
# Consumption can report a shared SNAT pool, not a dedicated IP. These are exact
# /32 rules from the two approved resources; never 0.0.0.0 or a regional range.
# Database TLS and separate credentials remain mandatory. This is pilot-only.
$existingRaw=& az postgres flexible-server firewall-rule list -g rg-gymvip -s $server -o json
if($LASTEXITCODE -ne 0){throw 'No se pudieron verificar reglas existentes'}
$existing=[Collections.Generic.HashSet[string]]::new()
foreach($rule in @($existingRaw | ConvertFrom-Json)){if($rule.startIpAddress -eq $rule.endIpAddress){[void]$existing.Add($rule.startIpAddress)}}
$pending=@($addresses | Where-Object {!$existing.Contains($_)})
$bearer=& az account get-access-token --resource https://management.azure.com/ --query accessToken -o tsv
if($LASTEXITCODE -ne 0 -or !$bearer){throw 'No hay sesión Azure autorizada'}
$client=[Net.Http.HttpClient]::new()
$client.Timeout=[TimeSpan]::FromSeconds(45)
$client.DefaultRequestHeaders.Authorization=[Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer',$bearer)
$bearer=$null
try {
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
      foreach($task in $tasks){$response=$task.GetAwaiter().GetResult();try{if(!$response.IsSuccessStatusCode){throw "Firewall rechazado: HTTP $([int]$response.StatusCode); no imprimir respuesta ni token"}}finally{$response.Dispose()}}
    } finally {foreach($request in $requests){$request.Dispose()}}
    Write-Output "PILOT_EGRESS_APPLIED=$([Math]::Min($offset+4,$pending.Count))/$($pending.Count)"
  }
  Write-Output "PILOT_DECLARED_EGRESS_ADDRESSES=$($addresses.Count); shared-pool=true; no-open-range=true"
} finally {$client.DefaultRequestHeaders.Authorization=$null;$client.Dispose();$bearer=$null}
