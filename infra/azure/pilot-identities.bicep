targetScope = 'resourceGroup'
param suffix string
param location string = 'westus'
param githubRepository string = 'gymvip-upeu/gymvip-backend'
@minValue(1)
param githubOwnerId int
@minValue(1)
param githubRepositoryId int

resource registry 'Microsoft.ContainerRegistry/registries@2023-07-01' existing = { name: 'gymvippilot${suffix}' }
resource vault 'Microsoft.KeyVault/vaults@2023-07-01' existing = { name: 'kv-gymvip-${suffix}' }
resource coreIdentity 'Microsoft.ManagedIdentity/userAssignedIdentities@2023-01-31' existing = { name: 'id-gymvip-pilot' }
resource commsIdentity 'Microsoft.ManagedIdentity/userAssignedIdentities@2023-01-31' = {
  name: 'id-gymvip-pilot-comms'
  location: location
  tags: { application: 'gymvip', environment: 'pilot' }
}
resource buildIdentity 'Microsoft.ManagedIdentity/userAssignedIdentities@2023-01-31' = {
  name: 'id-gymvip-pilot-build'
  location: location
  tags: { application: 'gymvip', environment: 'pilot' }
}
resource githubTrust 'Microsoft.ManagedIdentity/userAssignedIdentities/federatedIdentityCredentials@2023-01-31' = {
  parent: buildIdentity
  name: 'github-approved-work-branch'
  properties: {
    issuer: 'https://token.actions.githubusercontent.com'
    subject: 'repo:${split(githubRepository, '/')[0]}@${githubOwnerId}/${split(githubRepository, '/')[1]}@${githubRepositoryId}:ref:refs/heads/ACOSTA-MEJORAS-Y-ACTUALIZACIONES'
    audiences: ['api://AzureADTokenExchange']
  }
}
resource buildPush 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  scope: registry
  name: guid(registry.id, buildIdentity.id, 'AcrPush')
  properties: {
    principalId: buildIdentity.properties.principalId
    principalType: 'ServicePrincipal'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions','8311e382-0749-4cb8-b61a-304f252e45ec')
  }
}
resource commsPull 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  scope: registry
  name: guid(registry.id, commsIdentity.id, 'AcrPull')
  properties: {
    principalId: commsIdentity.properties.principalId
    principalType: 'ServicePrincipal'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions','7f951dda-4ed3-4680-a7ca-43fe172d538d')
  }
}
var coreNames = ['core-jdbc-url','core-db-user','core-db-password','core-jwt-secret','service-token','pilot-bootstrap-password']
var commsNames = ['comms-jdbc-url','comms-db-user','comms-db-password','service-token']
resource coreSecrets 'Microsoft.KeyVault/vaults/secrets@2023-07-01' existing = [for name in coreNames: { parent: vault, name: name }]
resource commsSecrets 'Microsoft.KeyVault/vaults/secrets@2023-07-01' existing = [for name in commsNames: { parent: vault, name: name }]
resource coreRead 'Microsoft.Authorization/roleAssignments@2022-04-01' = [for (name,index) in coreNames: {
  name: guid(vault.id,name,coreIdentity.id,'SecretsUser')
  scope: coreSecrets[index]
  properties: {
    principalId: coreIdentity.properties.principalId
    principalType: 'ServicePrincipal'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions','4633458b-17de-408a-b874-0445c86b69e6')
  }
}]
resource commsRead 'Microsoft.Authorization/roleAssignments@2022-04-01' = [for (name,index) in commsNames: {
  name: guid(vault.id,name,commsIdentity.id,'SecretsUser')
  scope: commsSecrets[index]
  properties: {
    principalId: commsIdentity.properties.principalId
    principalType: 'ServicePrincipal'
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions','4633458b-17de-408a-b874-0445c86b69e6')
  }
}]
output coreIdentityId string = coreIdentity.id
output commsIdentityId string = commsIdentity.id
output buildClientId string = buildIdentity.properties.clientId
