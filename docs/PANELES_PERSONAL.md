# Soporte de paneles móviles de sede

Fecha: 2026-11-30. Base: `origin/develop` be3094e. Rama: `JorgeQuispe/paneles-personal`.

## Contratos agregados

- CLIENTE: `POST /api/v1/member-app/plan-requests` con `{planId}` y `GET /current` (204 sin solicitud pendiente).
- Personal con `memberships.read` y `memberships.create`: `GET /api/v1/membership-plan-requests` y `PATCH /{id}` con `{status,note}`. Resultados: ATENDIDA o RECHAZADA; nota obligatoria de hasta 500 caracteres.
- Personal con `attendance.manage`: `GET /api/v1/attendance/terminals/{id}/challenge-qr`, con `matrix` (filas de bits), `expiresAtUtc` y `refreshIntervalSeconds`. Se valida la sede del terminal antes de emitir el desafío existente.

Flyway V54 agrega `membership_plan_requests`: titular, empresa, sede, instantánea del plan/precio/duración, estado, fechas y revisión. Un índice único parcial y el bloqueo del socio evitan duplicar solicitudes pendientes. La atención queda auditada y no activa una membresía ni registra pagos.

Los endpoints de administración de pedidos verifican empresa/sede también por ID y por ticket de retiro; conocer un ID o token ajeno no da acceso. La limpieza manual conserva orders.dispatch y se limita a la empresa/sede autorizada; el trabajo programado conserva la limpieza global interna. El mapeo del ticket se realiza dentro del RowMapper para evitar leer un ResultSet cerrado.

ZXing core 3.5.3 genera la matriz del QR. Se conserva el servicio autoritativo de desafíos, caducidad y consumo. El flujo existente de venta de membresías sigue exigiendo su Idempotency-Key y la cotización del servidor.

## Pruebas

Suite seleccionada de 49 pruebas aprobadas: AccountManagementIntegrationTest, StaffMobileScopeIntegrationTest, SupplementOrderUnitTest, OperationalRolePolicyTest, StaffDelegationPolicyTest, AttendanceScopeIntegrationTest, CoveragePolicyTest, MembershipDatesTest e IsolationGuardTest. El esquema de integración es exclusivamente `gymvip_test_jorge`; no se desactivó IsolationGuard.

Verificación HTTP local de ambas cuentas: auth/me, RBAC, métricas, socios, planes, terminales, accesos, pedidos, solicitudes, incidencias, borradores, áreas y existencias. Recepción obtiene 403 en cuentas y reportes; responsable accede a esas funciones. QR con matriz y caducidad; PDF/XLSX descargados; venta ficticia repetida con la misma clave devuelve el mismo pago.

## Entorno local de demostración

Contenedor `gymvip-backend-personal` en 8081 y PostgreSQL 17 existente en 15432. Se clonó la base anterior a `gymvip_personal`; no se sustituyó la base original. Se asignaron los datos heredados sin empresa/sede a la empresa de demostración y sede Central únicamente en esa copia. Esto no es una migración global aplicable a instalaciones reales.

Usuarios locales RECEPCION y GERENTE_SEDE, activos y asignados a Central, creados mediante el contrato de cuentas. Secretos y credenciales permanecen fuera de Git. Los compañeros necesitan su propio aprovisionamiento y configuración de base de datos.

## Segunda verificación

Se ejecutó `mvnw.cmd test` completo con el mismo esquema aislado: 589 pruebas, 0 fallos, 0 errores y 0 omitidas. Además se comprobaron 73 peticiones HTTP reales de ambos usuarios, incluyendo permisos negativos, fichas, cotizaciones, incidencias, borradores, áreas, entrada de stock idempotente, salida compensatoria y cierre de sesión con posterior rechazo del token. Los datos ficticios de borradores/incidencias se limpiaron después de comprobar sus resultados; no se publicaron comunicaciones ni se activaron canales externos.

## Compatibilidad para publicación

Se incorporó develop 22e860f, sin modificar main/develop directamente. Pedidos y challenge-qr aceptan organizationId/branchId opcionales; SUPER_ADMIN selecciona empresa y el resto conserva sus restricciones. Pedidos sin sede explícita siguen la sede del titular/cuenta y solo los datos heredados de la empresa predeterminada pueden usar Central como respaldo. El filtro conserva trim y el límite previo de 100. Las solicitudes de plan rechazan sedes inactivas o de otra empresa con error controlado.

Validación: suite completa de 596 pruebas y repetición ampliada de regresiones, con 598 casos acumulados aprobados. Los casos HTTP nuevos verifican contrato de solicitudes, limpieza por recepción limitada a su sede, contexto de administrador global y decodificación del QR mostrado usando el mismo formato de token del endpoint existente. No se copió la base local al servidor público.

La consulta de planes del socio también toma la empresa de la cuenta autenticada, conservando el mismo DTO y los planes de la empresa predeterminada para sus usuarios. Una regresión HTTP comprueba que no se ofrezcan planes de otra empresa. Total actualizado: 599 casos acumulados aprobados.

## Integración y comprobación del despliegue

La PR 25 se integró en develop el 30 de noviembre de 2026, commit de merge `9f493bdd049623b7002fde24dfbab14e58afa951`. GitHub Actions completó correctamente la suite y el empaquetado. El contenedor local se reconstruyó con el JAR final y responde UP, sin sustituir la base original.

El APK de demostración usa la URL pública de Render y las cuentas de personal se aprovisionaron mediante la API del servidor, sin copiar la base local. Tras el redeploy del 30 de noviembre, a las 14:47–14:49 de Lima se comprobaron 34/34 respuestas de lectura y permisos de ambos roles. Las rutas de solicitudes y challenge-qr respondieron 200; desde el APK se mostró el QR dinámico y la lista de solicitudes. La matriz recibida fue de 45×45, con refresco de 15 segundos y vencimiento. No se registraron asistencias ficticias ni ventas en el servidor público.
