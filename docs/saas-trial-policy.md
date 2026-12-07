# Licencias de prueba

La prueba conserva aprobación de SUPER_ADMIN, evidencia fiscal/contacto y activación del representante. No se crea una empresa operativa por consultar planes ni por enviar una solicitud.

`GET /api/v1/public/saas-trial-policy` es una consulta pública sin escrituras ni llamadas a proveedores:

```json
{"defaultDurationDays":14,"startsAt":"LICENSE_CREATION","approvalRequired":true,"contactActivationRequired":true,"automaticRenewal":false}
```

Los 14 días son la duración inicial predeterminada, desde el alta de la licencia; no desde la activación del contacto. Una fecha de vencimiento expresamente autorizada prevalece. La vigencia exacta de la empresa se consulta en su licencia.

En `POST /api/v1/platform/licenses`, TRIAL fuerza `autoRenew=false`, incluso si se recibe true. Una nueva licencia sin elección explícita tampoco se suscribe a renovación. Cambiar estado sin autoRenew conserva la elección previa; los demás estados admiten una elección explícita del operador autorizado. Esta bandera no es un cobro ni activa un procesador de pagos.

Al aprobar una nueva empresa, `branchesCount` sigue siendo una estimación conservada en la solicitud; los límites concedidos de sedes y personal proceden del plan seleccionado. Los límites históricos aceptados se mantienen y sus reajustes siguen requiriendo el flujo comercial existente. Una estimación inferior al plan tampoco reduce sus derechos.

V67 corrige únicamente auto_renew en licencias TRIAL, cambia el default a false y agrega CHECK contra TRIAL con renovación. No modifica importes, fechas ni límites históricos. La migración se valida con PostgreSQL en CI; su presencia en la rama no acredita que esté aplicada en Azure.

Pruebas reproducibles: `SaasLicensePolicyTest`, `SaasPlatformDomainTest`, `CompanyFiscalVerificationHttpTest` y `CompanyOnboardingCommandTest` sin base de datos; `SaasB2B2CIntegrationTest` y `CompanyFiscalVerificationIntegrationTest` con PostgreSQL sintético. El segundo grupo cubre límites por plan, estimación conservada, activación pendiente, REST protegido y restricción real de la base de datos. No requiere cobros ni mensajes externos.
