# Aceptación HTTP autenticada · V7

`AuthenticatedTenantAcceptanceIntegrationTest` inicia Spring en un puerto aleatorio ligado a `127.0.0.1`. Envía solicitudes HTTP con `HttpClient`, inicia sesión por BCrypt y verifica JWT contra sesiones persistidas. No sustituye al usuario con un principal de MockMvc.

La matriz comprende los 21 códigos de rol existentes, incluidos los alias históricos ADMIN, GERENTE y AUDITOR. Comprueba el endpoint de modalidades de membresía; no acredita todos los módulos para cada rol. Sus expectativas son explícitas: leer modalidades requiere tanto el permiso granular como el rol y el ámbito admitidos por el servicio. No crea roles ni concede permisos a auditores por inferencia.

Además verifica:

- Empresa/sede ajenas, contexto explícito de SUPER_ADMIN y Recepción heredada sin empresa pero con sede persistida.
- Retirada de rol, cambio de empresa/sede, cuenta inactiva, expiración y logout usando un JWT previamente válido. Los cambios de asignación son fixtures JDBC: no acreditan el flujo administrativo REST ni su revocación normal de sesiones.
- Firma alterada, contraseña incorrecta, cambio obligatorio de contraseña, alta MFA pendiente y desafío MFA de un solo uso.
- Sede inactiva, incluido omitir `branchId` para intentar evitar la validación de sede efectiva.
- Contrato corporativo por HTTP autenticado: creación idempotente, nominación autorizada, proyección propia y QR sintético. La revocación conserva el historial y el login, retira cobertura y no duplica el pago central.

## Reproducción

Requiere Java 21 y PostgreSQL de QA local y desechable. Usar exclusivamente `TEST_DB_JDBC_URL` con host loopback, credenciales sintéticas y `TEST_DB_SCHEMA=gymvip_test_jorge`; nunca usar una URL Azure/Render ni credenciales de producción. `IsolatedPostgresTestConfiguration` verifica destino y esquema antes de Flyway. El servicio PostgreSQL de `.github/workflows/ci.yml` ya configura este entorno.

```powershell
.\mvnw.cmd test "-Dtest=AuthenticatedTenantAcceptanceIntegrationTest"
```

Los fixtures de esta clase son visibles para las transacciones del servidor HTTP y se eliminan por sus UUID al terminar cada caso; no se truncan tablas. Se cierran el cliente HTTP y el contexto de Spring. Si se arranca un PostgreSQL temporal para la campaña, el operador debe detenerlo en `finally`, también ante fallos. No cargar archivos `.env` privados para esta campaña.

La expiración de sesión se prepara con el repositorio JPA de producción y se verifica después de persistir. Evita interpretar un `LocalDateTime` JDBC con una zona distinta de `hibernate.jdbc.time_zone` cuando el runner usa UTC. No altera la zona global de la JVM ni adelanta el reloj de autenticación.

## Límites de la evidencia

El pago es un asiento sintético previo en PostgreSQL, sin llamada a un proveedor. El QR es un desafío sintético, sin cámara o GPS. Fechas de cobertura y QR usan un reloj fijo exclusivo del contexto de prueba; MFA y JWT conservan su reloj real. La política de lectura histórica/escritura de una empresa inactiva requiere aceptación separada: no se deduce del bloqueo de una sede. El resultado no acredita autenticación productiva en Azure, navegación autenticada de todas las vistas, entrega push, cobros externos, pruebas físicas de Android o firma de iOS. No modifica migraciones ni código de producción y no requiere una imagen Azure o APK nueva.

Los resultados ejecutados, el SHA de revisión y el CI del mismo HEAD se registran en el PR. Mantener cobros reales desactivados y presupuesto de US$25/mes.
