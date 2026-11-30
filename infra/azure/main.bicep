targetScope = 'resourceGroup'

@allowed(['staging', 'production'])
param environment string
param location string = resourceGroup().location
param containerEnvironmentId string
param registryServer string
param identityId string
param coreImage string
param commsImage string
param coreSecretUrls object
param commsSecretUrls object
param commsPrivateUrl string
param allowedOrigins string
param staticLocation string
param staticPrefix string
@allowed(['simulation', 'production'])
param commsMode string = 'simulation'
@allowed(['simulation', 'production'])
param emailMode string = 'simulation'
@allowed(['simulation', 'resend'])
param emailProvider string = 'simulation'
param emailFrom string = ''
@allowed(['Free', 'Standard'])
param staticSku string = environment == 'production' ? 'Standard' : 'Free'
param publicAllowedOrigins string = 'https://gymvip.vercel.app'
@minValue(0)
@maxValue(3)
param minReplicas int = environment == 'production' ? 1 : 0

module core './runtime.bicep' = {
  name: 'gymvip-api-${environment}'
  params: {
    name: 'gymvip-api-${environment}'
    location: location
    environmentId: containerEnvironmentId
    image: coreImage
    port: 8080
    healthPath: '/api/v1/health/readiness'
    registryServer: registryServer
    identityId: identityId
    minReplicas: minReplicas
    secretUrls: coreSecretUrls
    publicConfig: {
      PORT: '8080'
      SPRING_PROFILES_ACTIVE: 'prod'
      APP_SEED_DEV_DEFAULTS_ENABLED: 'false'
      CORS_ALLOWED_ORIGINS: allowedOrigins
      CORS_PUBLIC_ALLOWED_ORIGINS: publicAllowedOrigins
      APP_COMMS_URL: commsPrivateUrl
      GYMVIP_MANAGEMENT_ENDPOINTS: 'health,info,prometheus'
      GYMVIP_OPERATIONS_METRICS_ENABLED: 'true'
      CULQI_LIVE_ENABLED: 'false'
    }
  }
}

module comms './runtime.bicep' = {
  name: 'gymvip-comms-${environment}'
  params: {
    name: 'gymvip-comms-${environment}'
    location: location
    environmentId: containerEnvironmentId
    image: commsImage
    port: 8085
    healthPath: '/actuator/health'
    registryServer: registryServer
    identityId: identityId
    minReplicas: minReplicas
    secretUrls: commsSecretUrls
    publicConfig: {
      PORT: '8085'
      COMMS_MODE: commsMode
      EMAIL_MODE: emailMode
      EMAIL_PROVIDER: emailProvider
      EMAIL_FROM: emailFrom
      GYMVIP_MANAGEMENT_ENDPOINTS: 'health,info,prometheus'
      GYMVIP_OPERATIONS_METRICS_ENABLED: 'true'
    }
  }
}

resource staticSites 'Microsoft.Web/staticSites@2023-12-01' = [for site in ['portal', 'publico']: {
  name: '${staticPrefix}-${site}-${environment}'
  location: staticLocation
  sku: { name: staticSku, tier: staticSku }
  properties: { stagingEnvironmentPolicy: 'Disabled' }
}]

output apiFqdn string = core.outputs.fqdn
output commsFqdn string = comms.outputs.fqdn
