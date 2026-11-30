function Assert-AzurePilotFirewall {
  param([object[]]$Rules,[string[]]$ApprovedAddresses)
  foreach($rule in $Rules){
    $parsed=$null
    if($rule.startIpAddress -ne $rule.endIpAddress -or $rule.startIpAddress -eq '0.0.0.0' -or
       ![Net.IPAddress]::TryParse($rule.startIpAddress,[ref]$parsed) -or
       $parsed.AddressFamily -ne [Net.Sockets.AddressFamily]::InterNetwork){throw 'Firewall piloto contiene rango abierto, AllowAzureServices o dirección inválida; no se modificará automáticamente'}
    if($rule.name -ne 'temporary-operator' -and $rule.startIpAddress -notin $ApprovedAddresses){throw 'Firewall piloto contiene una IP fuera del manifiesto aprobado; requiere revisión'}
  }
}
