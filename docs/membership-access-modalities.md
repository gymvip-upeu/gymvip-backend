# Modalidades de membresía · código local pendiente de validación

V70 agrega condiciones explícitas a plans y plan_versions, conservando INDIVIDUAL para todo el historial anterior. Los cambios de catálogo generan una versión nueva. Cambiar condiciones en una versión ya contratada queda restringido en PostgreSQL. Actualizar un plan desde el formulario nuevo exige expectedVersion; clientes anteriores que omiten accessTerms conservan la modalidad existente.

| Modalidad | Condiciones por período pagado |
| --- | --- |
| INDIVIDUAL | Una persona, duración y precio configurados. Se conserva el flujo anterior. |
| FAMILY | De2 a20 personas distintas incluido titular; beneficiarios nominados de la misma empresa/sede, con ficha propia y consentimiento. El precio es por grupo. |
| STUDENT | Una persona; evidencia de estudios revisada por personal autorizado y vigente para todo el período contratado. No se deduce del DNI ni se inventa una tarifa reducida. |
| SESSIONS | Una persona y1–10000 asistencias por período. Se descuenta una por día de asistencia registrado, no por cotizar, comprar o reservar. El saldo caduca con el período y no se acumula automáticamente. |

## Catálogo y contratación

CreatePlanRequest y UpdatePlanRequest admiten accessTerms: mode, maxMembers e includedSessions (null fuera de SESSIONS). PlanResponse y MembershipQuoteResponse devuelven las condiciones. La cotización incluye estas condiciones y la acreditación en su huella; una modificación obliga a cotizar de nuevo antes de cobrar. El recibo conserva la política escrita en el período. Las promociones grupales anteriores se conservan para INDIVIDUAL; no se apilan sobre las nuevas modalidades.

La verificación estudiantil se revisa antes de generar una cotización válida y al confirmar la compra. El alta de período también tiene una guarda de base de datos. Sustituir la acreditación no puede reducir la cobertura de períodos estudiantiles pagados: retirarla requiere revocación explícita. Se conservan evidencia privada de referencia y auditoría; no se guardan documentos completos en esos campos ni se asume una verificación externa de estudios.

## API administrativa de derechos

Base: /api/v1/memberships/clients/{clientId}/access. Todas las operaciones requieren ámbito autorizado; SUPER_ADMIN debe indicar organizationId. branchId es opcional para alcance corporativo y obligatorio de hecho para cuentas limitadas a sede. Las fichas sin sede se deben regularizar; no se inventa una sede predeterminada.

| Método y sufijo | Permiso | Datos principales |
| --- | --- | --- |
| GET base | memberships.read | Resumen, fecha de servidor, acreditación actual, últimos30 períodos propios, períodos como beneficiario y nominados de esos períodos. |
| GET /family-candidates?query=… | memberships.create | Búsqueda de2–80 caracteres por nombre/código, máximo20 fichas activas de la sede del titular; no se exige escribir UUID. |
| POST /student | members.update | requestId, expectedVerificationId (null si no hay activa), institución, referencia interna, validFrom/validUntil y evidenceReviewed=true. |
| POST /student/{verificationId}/revoke | members.update | Motivo de5–300 caracteres. Conserva el historial y deja auditoría. |
| POST /periods/{periodId}/beneficiaries | memberships.create | beneficiaryClientId seleccionado del buscador, vínculo, consentConfirmed=true, expectedRevision. |
| POST /periods/{periodId}/beneficiaries/{beneficiaryId}/revoke | memberships.create | expectedRevision. Baja lógica, sin transferir plaza a otra persona. |

Roles administrativos canónicos permitidos en lectura: SUPER_ADMIN, ADMIN_EMPRESA, GERENTE_GENERAL, GERENTE_SEDE, RECEPCION, CAJERO y AUDITOR_EMPRESA; los seis primeros pueden escribir solo cuando cuentan además con el permiso de la operación. ADMIN/GERENTE/AUDITOR conservan su alias. El rol de socio no accede a esta API administrativa ni a evidencias ajenas por compartir sede. El acceso propio a gimnasio/reservas utiliza la cobertura existente.

## Consistencia

Las asignaciones familiares bloquean las fichas y el período, comparan revisión, verifican pago, estado, sede, cupo y ausencia de cobertura solapada. Se limita el número de personas distintas durante el período, incluso si alguna causa baja. Se puede reactivar a la misma persona; no se crean cuentas ni se comparten credenciales. Una cancelación del período o baja de ficha impide cobertura derivada.

membership_access_periods deriva derechos de períodos no cancelados, versiones y pagos completos, excluyendo reembolsos completos. Se usa en cobertura y reservas. La lista de espera existente comprueba la cobertura para la fecha de clase al promocionar, sin crear una segunda cola.

El saldo de sesiones pertenece al período. El consumo bloquea al socio y su saldo, escribe un ledger único por asistencia/día y se confirma en la misma transacción que la asistencia manual o QR. Si falla, no se confirma la asistencia ni se mantiene el descuento. Repetir el check-in ya registrado no vuelve a consumir ni exige una sesión adicional; las fichas inactivas siguen rechazadas. No se habilita una edición manual de saldos ni se borra el ledger al cancelar la compra.

Si el paquete actual se agotó, una renovación por sesiones puede iniciar desde hoy en lugar de esperar al vencimiento calendario. Los saldos no se suman en una bolsa sin vigencia: cada período mantiene sus fechas y se consume primero el que antes vence. El contrato conserva el mayor vencimiento ya pagado, sin acortar períodos futuros. La cotización se vuelve a comprobar antes de registrar la compra. El reintento de asistencia del día solo se conserva si sigue habiendo derecho válido o una sesión ya consumida de un período aún elegible; una revocación/cancelación/reembolso completo no se elude con un registro anterior.

## Estado real

Implementación local en Desarrollo-de-gym-multiempresa. Pruebas, concurrencia, Flyway, compilación, integración móvil y revisión independiente: NO EJECUTADO, por instrucción de dejarlas al final. V70 no está aplicada en Azure. No hay nueva APK de este corte ni cambios de proveedores, cobros reales, secretos o infraestructura. La mera existencia del código no acredita funcionamiento verificado ni cierra toda la fase2.
