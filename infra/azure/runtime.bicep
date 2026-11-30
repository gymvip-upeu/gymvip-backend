param name string
param location string
param environmentId string
param image string
param port int
param healthPath string
param registryServer string
param identityId string
param publicConfig object
param secretUrls object
param externalIngress bool = true
param ipSecurityRestrictions array = []
@minValue(0)
@maxValue(3)
param minReplicas int = 0
@minValue(1)
@maxValue(3)
param maxReplicas int = 3

var secretNames = items(secretUrls)
var environmentValues = [for entry in items(publicConfig): { name: entry.key, value: entry.value }]
var environmentSecrets = [for entry in secretNames: { name: entry.key, secretRef: toLower(replace(entry.key, '_', '-')) }]
resource app 'Microsoft.App/containerApps@2024-03-01' = {
  name: name
  location: location
  identity: {
    type: 'UserAssigned'
    userAssignedIdentities: {
      '${identityId}': {}
    }
  }
  properties: {
    managedEnvironmentId: environmentId
    configuration: {
      activeRevisionsMode: 'Single'
      ingress: {
        // In an internal workload environment, this ingress is reachable only within the VNet.
        external: externalIngress
        targetPort: port
        transport: 'http'
        allowInsecure: false
        ipSecurityRestrictions: ipSecurityRestrictions
      }
      registries: [{ server: registryServer, identity: identityId }]
      secrets: [for entry in secretNames: {
        name: toLower(replace(entry.key, '_', '-'))
        keyVaultUrl: entry.value
        identity: identityId
      }]
    }
    template: {
      containers: [{
        name: name
        image: image
        resources: { cpu: json('0.5'), memory: '1Gi' }
        env: concat(environmentValues, environmentSecrets)
        probes: [{
          type: 'Startup'
          tcpSocket: { port: port }
          periodSeconds: 5
          failureThreshold: 60
        }, {
          type: 'Readiness'
          httpGet: { path: healthPath, port: port, scheme: 'HTTP' }
          periodSeconds: 15
          initialDelaySeconds: 15
          failureThreshold: 3
        }]
      }]
      scale: { minReplicas: minReplicas, maxReplicas: maxReplicas }
    }
  }
}
output fqdn string = app.properties.configuration.ingress.fqdn
