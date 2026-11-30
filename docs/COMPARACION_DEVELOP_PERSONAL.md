# Comparación de soporte móvil con develop

Revisión inicial: 30 de noviembre de 2026. Base consultada: `origin/develop` 22e860f. Rama revisada inicialmente: `JorgeQuispe/paneles-personal` 17720fd. Los hallazgos históricos siguientes se corrigieron posteriormente en esta misma rama, como se detalla al final.

## Ampliaciones compatibles por contrato

1. MemberPlanRequestController agrega POST member-app/plan-requests y GET member-app/plan-requests/current. No reemplaza la consulta de planes, la cotización ni la venta existentes.
2. StaffPlanRequestController agrega GET membership-plan-requests y PATCH membership-plan-requests/{id}. Su atención registra un resultado; no cambia pagos, membresías ni vigencias. Exige permisos existentes de lectura/creación de membresías y excluye CLIENTE.
3. V54 crea exclusivamente membership_plan_requests y sus índices. develop llega a V53: no se observó colisión de versión en Git. Debe comprobarse por separado el historial Flyway de la base desplegada. No modifica tablas existentes ni las cuentas del equipo.
4. AttendanceQrController agrega GET attendance/terminals/{id}/challenge-qr. develop ya tiene GET attendance/terminals/{id}/challenge. La ampliación usa el mismo generador de desafíos y añade una matriz QR mediante ZXing; mantiene el formato del token, su vigencia y la validación de asistencia existentes. Emitir el QR escribe un desafío temporal igual que la ruta original.
5. El arreglo de SupplementOrderService conserva DTOs y consultas y mueve el mapeo al interior del RowMapper para evitar leer un ResultSet cerrado.

## Cambios que sí alteran el comportamiento existente

AdminOrderController y OrderScopeGuard no son meras ampliaciones:

- El listado deja de consultar globalmente todos los pedidos y aplica empresa/sede. Las comprobaciones también alcanzan lectura por ID, pago, preparación y entrega.
- El JOIN directo por branch_id excluye pedidos heredados que tengan esa columna nula. develop todavía contempla datos heredados en otras áreas. No se ha establecido que la base remota esté libre de esos registros.
- El contexto de SUPER_ADMIN requiere empresa explícita, pero estas rutas no reciben parámetros de selección de empresa/sede. Debe resolverse ese contrato antes de integrarlas para administración global.
- El filtro de estado nuevo omite el trim que hacía el servicio anterior. Debe conservarse la normalización previa.
- cleanup-expired antes quedaba bajo orders.dispatch; ahora exige ROLE_SUPER_ADMIN. Personal o herramientas que lo invocaran con permisos anteriores recibirían 403.
- El límite de 100 pedidos se conserva; no es una diferencia nueva.

Estas restricciones pueden ser mejoras de aislamiento, pero no debe describirse la rama completa como un cambio sin impacto funcional.

## Usuarios de demostración

RECEPCION y GERENTE_SEDE ya existen en develop, igual que el alta de personal, BCrypt y las reglas de delegación. Crear las dos cuentas mediante la API agrega datos de prueba y auditoría, sin cambiar el catálogo de permisos. Deben asignarse explícitamente a una empresa/sede válida del servidor remoto y respetar duplicados y reglas de acceso. No se debe sustituir la base desplegada por gymvip_personal ni trasladar automáticamente las correcciones de asociación de datos heredados realizadas en la copia local.

## Integración recomendada

Separar una incorporación con los tres controladores nuevos, MembershipPlanRequestService, V54 y la dependencia ZXing. Revisar el arreglo JDBC como corrección aislada. Tramitar las restricciones de pedidos en una revisión separada, incluyendo casos de datos heredados, administración global y herramientas de limpieza.

La mezcla de árboles Git con develop se comprobó sin conflictos; esto solo acredita compatibilidad textual. La implementación local registró 589 pruebas completas aprobadas. Estas pruebas no certifican la configuración o los datos de la base remota ni su comportamiento tras un despliegue.

## Resolución aplicada antes de publicar

- Datos heredados: el ámbito se obtiene de la sede del pedido, del titular o de su cuenta. El respaldo a Central queda limitado a cuentas heredadas de la empresa predeterminada; no importa pedidos sin asignación de otra empresa.
- Administración global: parámetros opcionales organizationId y branchId en todos los accesos administrativos de pedidos y en challenge-qr. Se sigue exigiendo empresa explícita a SUPER_ADMIN.
- Filtros: restituido trim, con estado sin distinguir mayúsculas y el mismo límite de 100.
- Limpieza manual: orders.dispatch se conserva; la selección y el bloqueo de reservas vencidas se limitan al contexto autorizado. El trabajo programado interno sigue operando globalmente.
- Solicitudes: sedes inactivas o incongruentes con la empresa del titular producen un rechazo controlado, sin error interno ni activación de membresías.
- Se completaron 598 casos de prueba acumulados sin fallos, incluyendo regresiones de datos heredados y aislamiento, y pruebas HTTP con decodificación del QR. El código se encuentra preparado para integración; el estado de publicación del servidor debe verificarse por separado.

## Resultado final de integración

La regresión de planes por empresa elevó la verificación a 599 pruebas aprobadas. La PR 25 se integró en develop, merge `9f493bdd049623b7002fde24dfbab14e58afa951`, después de completar CI. Las diferencias iniciales de aislamiento, limpieza y contexto global quedan resueltas por las correcciones anteriores. Tras el redeploy de Render se comprobaron 34/34 consultas y restricciones de ambos roles, además de challenge-qr (200). El APK mostró el QR dinámico y abrió la lista de solicitudes en la URL pública el 30 de noviembre a las 14:47–14:49 de Lima.
