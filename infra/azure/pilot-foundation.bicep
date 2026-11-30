targetScope = 'resourceGroup'

@description('Low-traffic, isolated pilot. Production templates remain unchanged.')
param suffix string
param applicationLocation string = 'westus'
param databaseLocation string = 'northcentralus'
param operatorObjectId string
param operatorIp string
@secure()
param administratorPassword string

var tags = { application: 'gymvip', environment: 'pilot', monthlyBudgetUsd: '25', dataClassification: 'synthetic-only' }
resource registry 'Microsoft.ContainerRegistry/registries@2023-07-01' = {
  name: 'gymvippilot${suffix}'
  location: applicationLocation
  tags: tags
  sku: { name: 'Basic' }
  properties: { adminUserEnabled: false, publicNetworkAccess: 'Enabled' }
}
resource identity 'Microsoft.ManagedIdentity/userAssignedIdentities@2023-01-31' = {
  name: 'id-gymvip-pilot'
  location: applicationLocation
  tags: tags
}
resource vault 'Microsoft.KeyVault/vaults@2023-07-01' = {
  name: 'kv-gymvip-${suffix}'
  location: applicationLocation
  tags: tags
  properties: {
    tenantId: tenant().tenantId
    sku: { family: 'A', name: 'standard' }
    enableRbacAuthorization: true
    enableSoftDelete: true
    softDeleteRetentionInDays: 7
    publicNetworkAccess: 'Enabled'
  }
}
resource pullRole 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  name: guid(registry.id, identity.id, 'AcrPull')
  scope: registry
  properties: { roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', '7f951dda-4ed3-4680-a7ca-43fe172d538d'), principalId: identity.properties.principalId, principalType: 'ServicePrincipal' }
}
resource secretOperatorRole 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  name: guid(vault.id, operatorObjectId, 'SecretsOfficer')
  scope: vault
  properties: { roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', 'b86a8fe4-44ce-4948-aee5-eccb2c155cd7'), principalId: operatorObjectId, principalType: 'User' }
}
resource postgres 'Microsoft.DBforPostgreSQL/flexibleServers@2024-08-01' = {
  name: 'pg-gymvip-pilot-${suffix}'
  location: databaseLocation
  tags: tags
  sku: { name: 'Standard_B1ms', tier: 'Burstable' }
  properties: {
    version: '18'
    administratorLogin: 'pilot_owner'
    administratorLoginPassword: administratorPassword
    storage: { storageSizeGB: 32, autoGrow: 'Disabled' }
    backup: { backupRetentionDays: 7, geoRedundantBackup: 'Disabled' }
    highAvailability: { mode: 'Disabled' }
    network: { publicNetworkAccess: 'Enabled' }
  }
}
resource operatorFirewall 'Microsoft.DBforPostgreSQL/flexibleServers/firewallRules@2024-08-01' = {
  parent: postgres
  name: 'temporary-operator'
  properties: { startIpAddress: operatorIp, endIpAddress: operatorIp }
}
resource databases 'Microsoft.DBforPostgreSQL/flexibleServers/databases@2024-08-01' = [for database in ['gymvip_pilot_core', 'gymvip_pilot_comms']: {
  parent: postgres
  name: database
  properties: { charset: 'utf8', collation: 'en_US.utf8' }
}]
output registryServer string = registry.properties.loginServer
output identityId string = identity.id
output vaultName string = vault.name
output databaseHost string = postgres.properties.fullyQualifiedDomainName
