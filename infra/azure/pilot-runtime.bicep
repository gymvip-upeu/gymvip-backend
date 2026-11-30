targetScope = 'resourceGroup'

param existingEnvironmentId string
param coreIdentityId string
param commsIdentityId string
param registryServer string
param coreImage string
param commsImage string
param vaultUri string
param operatorIp string
param allowedOrigins string
param publicAllowedOrigins string
param location string = 'westus'
param coreRevision string

var coreSecrets = {
  DB_JDBC_URL: '${vaultUri}secrets/core-jdbc-url'
  DB_USERNAME: '${vaultUri}secrets/core-db-user'
  DB_PASSWORD: '${vaultUri}secrets/core-db-password'
  JWT_SECRET: '${vaultUri}secrets/core-jwt-secret'
  COMMS_SERVICE_TOKEN: '${vaultUri}secrets/service-token'
  APP_SUPER_ADMIN_INITIAL_PASSWORD: '${vaultUri}secrets/pilot-bootstrap-password'
}
var commsSecrets = {
  COMMS_DB_URL: '${vaultUri}secrets/comms-jdbc-url'
  COMMS_DB_USERNAME: '${vaultUri}secrets/comms-db-user'
  COMMS_DB_PASSWORD: '${vaultUri}secrets/comms-db-password'
  COMMS_SERVICE_TOKEN: '${vaultUri}secrets/service-token'
}

module comms './runtime.bicep' = {
  name: 'gymvip-pilot-comms-runtime'
  params: {
    name: 'gymvip-comms-pilot'
    location: location
    environmentId: existingEnvironmentId
    identityId: commsIdentityId
    registryServer: registryServer
    image: commsImage
    port: 8085
    healthPath: '/api/v1/health'
    externalIngress: false
    minReplicas: 0
    maxReplicas: 1
    secretUrls: commsSecrets
    publicConfig: {
      PORT: '8085'
      COMMS_MODE: 'simulation'
      EMAIL_MODE: 'simulation'
      EMAIL_PROVIDER: 'simulation'
      GYMVIP_MANAGEMENT_ENDPOINTS: 'health'
      SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE: '2'
      SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE: '0'
    }
  }
}

module core './runtime.bicep' = {
  name: 'gymvip-pilot-core-runtime'
  params: {
    name: 'gymvip-api-pilot'
    location: location
    environmentId: existingEnvironmentId
    identityId: coreIdentityId
    registryServer: registryServer
    image: coreImage
    port: 8080
    healthPath: '/api/v1/health/readiness'
    externalIngress: true
    ipSecurityRestrictions: [{
      name: 'pilot-operator'
      action: 'Allow'
      ipAddressRange: '${operatorIp}/32'
      description: 'Pilot restricted to the operator network; synthetic data only.'
    }]
    minReplicas: 0
    maxReplicas: 1
    secretUrls: coreSecrets
    publicConfig: {
      PORT: '8080'
      SPRING_PROFILES_ACTIVE: 'prod'
      APP_SEED_DEV_DEFAULTS_ENABLED: 'false'
      APP_GIT_COMMIT: coreRevision
      CORS_ALLOWED_ORIGINS: allowedOrigins
      CORS_PUBLIC_ALLOWED_ORIGINS: publicAllowedOrigins
      APP_COMMS_URL: 'https://${comms.outputs.fqdn}'
      GYMVIP_MANAGEMENT_ENDPOINTS: 'health'
      CULQI_LIVE_ENABLED: 'false'
      APP_MEMBER_SIGNUP_ENABLED: 'false'
      SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE: '3'
      SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE: '0'
    }
  }
}

output apiFqdn string = core.outputs.fqdn
output commsFqdn string = comms.outputs.fqdn
