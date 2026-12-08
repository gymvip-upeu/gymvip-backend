# Reservas y lista de espera · Fase 2

Implementación local NO VALIDADA, 7 de diciembre de 2026. Requiere V68–V71 y cobertura por modalidades del corte anterior. Pruebas y builds diferidos al cierre por instrucción del propietario. No está publicado este incremento ni se activaron cobros reales.

## Reglas

Se conserva class_reservations, su índice de reserva abierta única por clase/socio, sus eventos y notification_outbox. RESERVADA ocupa cupo, LISTA_ESPERA conserva orden y CANCELADA conserva historial. Las lecturas no promueven ni escriben. La posición cuenta las solicitudes en espera y no garantiza cupo: se revalida cuenta/ficha, sede, cobertura y horario antes de promover.

Reserva y cancelación serializan las mutaciones por sede y después por clase. La promoción recorre reserved_at e id, cubre los cupos libres y omite candidatos no elegibles sin borrar su solicitud. Un solicitante nuevo no adelanta a personas elegibles que esperan. Se rechazan reservas confirmadas con intervalos superpuestos; los horarios contiguos son distintos. Reservar y promover no consumen sesiones: la asistencia aplica V70. Medir la contención por sede antes de sustituirla por coordinación más granular.

## Contratos

- GET /api/v1/training/classes: añade waitingCount, myWaitlistPosition, myReservationId, revision y manageableByMe. Los datos propios corresponden al socio autenticado. manageableByMe indica el límite de clase del actor y no sustituye sus permisos. Conserva spaceId/spaceName.
- GET /api/v1/training/classes/{classId}/reservations: permiso training.classes.roster y contexto organizationId/branchId. Añade waitlistPosition; no expone correos, documentos ni credenciales. Entrenador ordinario solo sus clases; conserva alias canónicos.
- POST /api/v1/training/classes/{classId}/reserve: permiso training.classes.reserve. Nuevo cuerpo {requestId: UUID}. La clave queda vinculada al socio y reserva creada o ya abierta en class_reservation_requests. Una repetición devuelve su estado actual, incluso CANCELADA, sin crear otra reserva. La misma clave en otra clase se rechaza. Respuesta: reservationId, classId, status y waitlistPosition cuando espera.
- POST /api/v1/training/classes/{classId}/cancel: mismo permiso de socio. Nuevo cuerpo {reservationId: UUID}. Verifica titular, clase y reserva concreta. Repetir esa cancelación no toca otra reserva posterior. Antes del inicio cancela y considera la promoción; después se rechaza. Clientes históricos sin cuerpo conservan la operación por clase, sin la garantía del ID concreto; no deben reintentar automáticamente.
- POST /api/v1/training/classes/{classId}/cancel-class: permiso training.classes.manage y contexto organizationId/branchId. Cuerpo {expectedRevision: entero no negativo, reason: 5–300 caracteres}. Solo PROGRAMADA futura y autorizada; entrenador ordinario solo sus clases. Cambia a CANCELADA, incrementa revisión, registra actor/motivo y cancela solicitudes abiertas sin borrar eventos. Repetir actor/revisión/motivo confirma el resultado anterior sin avisos duplicados.

Cancelar la clase no revierte pagos, membresías ni sesiones de otras asistencias. Los avisos a participantes reutilizan la outbox y el personal conserva su consulta de avisos por ámbito. Una fila de outbox no demuestra entrega push real.

## Clientes y límites

La web usa puerto/casos de uso específicos con adaptador HTTP y mapeo. Exige las extensiones V71 y no convierte una respuesta antigua en contadores vacíos. Clases, participantes y rutinas tienen errores separados. Cancelación con confirmación/motivo y bloqueo de reenvío ante resultado incierto.

La app muestra posición/espera y valida la respuesta sin valor predeterminado RESERVADA. Captura origen, cuenta y token por operación y rechaza una sesión reemplazada. Reservas online sin cola offline; conserva la última consulta como tal ante fallos y deshabilita cambios. No se ha generado una APK nueva de este corte.

NO EJECUTADO: migración V71, concurrencia/FIFO/solapamientos, repetición de reserva/cancelación, autorización/alias, notificaciones, sesión reemplazada, UI 390/1440, foco, builds y CI. No hereda evidencias de PR46/21 ni de APK20.
