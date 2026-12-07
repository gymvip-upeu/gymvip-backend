# API de traslado de membresía

El traslado mueve la sede operativa del socio y de su cuenta dentro de la misma empresa. Conserva contrato, periodos pagados, fechas, importes y recibos. No equivale a guardar una sede favorita. Solicitar no cambia cobertura ni sede; aprobar realiza el cambio en la misma transacción que decisión, auditoría y avisos locales.

## Política y elegibilidad

V64 agrega `plans.transfer_allowed`, deshabilitado por defecto, y `transfer_policy_revision`. Ningún texto de condiciones ni nombre comercial habilita la operación. Una cuenta corporativa autorizada debe configurar la política explícitamente con motivo y revisión esperada. No se habilitan planes heredados automáticamente.

El socio debe tener una única ficha inequívoca, rol CLIENTE único, cuenta/ficha activas y una membresía GYM con periodo pagado vigente en America/Lima. Se utiliza el mismo criterio de pago de cobertura: periodo no cancelado, importe de la versión, moneda PEN y contrato correspondiente. Las sedes y empresa deben estar activas, el plan vigente debe pertenecer a esa empresa y permitir traslados. No se traslada una cuenta con otro contrato de servicio activo que requiera revisión. La sede de la cuenta debe ser consistente con la ficha; los campos heredados ausentes se resuelven desde la relación persistida única.

Solo existe una solicitud pendiente por socio. Las escrituras participan en el bloqueo transaccional de cambios de roles existente antes de resolver al actor; después siguen el orden cuenta, ficha, contrato, política y sedes. Antes de aprobar se bloquean y revalidan esas fuentes y el rol actual del solicitante. Una promoción a personal, política deshabilitada, pago inválido, periodo cancelado/vencido o sede desactivada impide aprobar y conserva la solicitud pendiente para revisión o cancelación.

## Autoservicio del socio

Todos los endpoints usan la identidad autenticada, sin aceptar identificador de otro socio:

| Método | Ruta `/api/v1` | Resultado |
| --- | --- | --- |
| GET | `/member/membership-transfers/eligibility` | Elegibilidad, motivo, membresía, origen, plan, solicitud pendiente y destinos activos de la empresa. |
| GET | `/member/membership-transfers` | Historial propio, hasta 200 registros recientes. |
| POST | `/member/membership-transfers` | Crea `{requestId,membershipId,destinationBranchId,reason}`. UUID de referencia estable y motivo de 1–500 caracteres. |
| POST | `/member/membership-transfers/{id}/cancel` | Cancela únicamente una solicitud propia pendiente; sin cuerpo. |

`Eligibility` contiene `membershipId`, `organizationId`, `originBranchId`, `originBranchName`, `planName`, `eligible`, `reasonCode`, `pendingTransferId` y `destinations:[{id,name}]`. Motivos: `ELIGIBLE`, `NO_UNAMBIGUOUS_MEMBERSHIP`, `ACCOUNT_UNAVAILABLE`, `AMBIGUOUS_ACCOUNT`, `ACCOUNT_SCOPE_MISMATCH`, `ORIGIN_UNAVAILABLE`, `MEMBERSHIP_NOT_CURRENT`, `PLAN_UNAVAILABLE`, `PLAN_POLICY_DISABLED`, `OTHER_MEMBERSHIP_REQUIRES_REVIEW`, `PENDING_TRANSFER`, `NO_DESTINATION`.

Repetir el mismo `requestId`, membresía, destino y motivo devuelve la solicitud original incluso tras resolverla. Reutilizar la referencia con contenido distinto produce conflicto. Los bloqueos por cuenta y la restricción única impiden solicitudes paralelas duplicadas.

## Operación autorizada

| Método | Ruta `/api/v1` | Contrato |
| --- | --- | --- |
| GET | `/membership-transfers?organizationId&branchId` | Listado de hasta 200 solicitudes de su ámbito. |
| POST | `/membership-transfers/{id}/decision?organizationId&branchId` | `{status:"APROBADA"\|"RECHAZADA",reason}`; motivo requerido. |
| GET | `/plans/{id}/transfer-policy?organizationId` | `{allowed,revision}` con `plans.read`. |
| PATCH | `/plans/{id}/transfer-policy?organizationId` | `{allowed,expectedRevision,reason}` con `plans.manage` y rol corporativo autorizado. |

Listado y decisión requieren `memberships.renew` y uno de SUPER_ADMIN, ADMIN_EMPRESA/ADMIN, GERENTE_GENERAL/GERENTE o GERENTE_SEDE. El gerente de sede decide sobre el origen asignado; recibir avisos como responsable del destino no concede autorización para aprobar la salida. Un rol mixto con GERENTE_SEDE conserva esa restricción. SUPER_ADMIN requiere empresa seleccionada explícitamente. Auditoría, recepción y soporte de plataforma no deciden. Solo SUPER_ADMIN y los roles corporativos indicados pueden cambiar una política de plan.

`Transfer` devuelve `id`, `requestId`, `membershipId`, `organizationId`, `originBranchId`, `destinationBranchId`, `status`, `reason`, `decisionReason`, `requestedAt`, `decidedAt`, `memberName`, `originBranchName`, `destinationBranchName` y `planName`. Los nombres permiten mostrar el flujo sin UUID visibles. Los estados son PENDIENTE, APROBADA, RECHAZADA y CANCELADA. Repetir una decisión terminal idéntica o la cancelación ya completada conserva el resultado sin repetir auditoría ni avisos; cambiar la decisión terminal produce conflicto.

## Avisos y límites de entrega

La outbox existente guarda avisos APP con estado AVAILABLE y una clave por traslado, estado y cuenta. Se incorporan a la bandeja canónica, contador, lectura y archivo. La vista `membership_transfer_notices` revalida el destinatario actual: socio, responsables corporativos y gerentes pertinentes de origen/destino, con exclusión de SUPER_ADMIN y SOPORTE_PLATAFORMA. Si cambia el rol o ámbito, desaparece el acceso al aviso operativo. No se invoca correo, WhatsApp ni push externo; AVAILABLE acredita disponibilidad local, no entrega por un proveedor.

## Verificación reproducible

`MembershipTransferServiceTest` comprueba autorización, idempotencia, cambios de política y ausencia de efectos antes de aprobar. `MembershipTransferContractTest` comprueba rutas, ámbito y validación HTTP; `MembershipTransferSecurityHttpTest` aplica los filtros y permisos HTTP reales con servicios simulados. `MembershipTransferIntegrationTest` usa PostgreSQL/Flyway para verificar cambios efectivos, conservación de cobertura, avisos, roles y revalidación. `MembershipTransferConcurrencyIntegrationTest` confirma con conexiones transaccionales separadas la idempotencia concurrente, conflicto de revisión de política y exclusión entre aprobar y cancelar. La suite de CI ejecuta estos casos junto a las regresiones existentes. Consultar el resultado del HEAD publicado; la mera presencia de estas pruebas no acredita una ejecución aprobada.

Quedan fuera de esta entrega la ejecución en dispositivo físico, publicación de API/APK y entrega externa de notificaciones. La configuración explícita de cada política corresponde al administrador autorizado; esta migración no la decide por él.
