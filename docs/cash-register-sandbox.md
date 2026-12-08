# Caja, arqueo y POS · Fase 3

Código local NO VALIDADO del 7 de diciembre de 2026. Rama Desarrollo-de-gym-multiempresa. Requiere V72 junto al corte anterior. Pruebas, builds, revisión y CI quedan al final por instrucción del propietario. No hay despliegue ni cobros reales de este incremento.

## Alcance

CashRegisterController delega en CashRegisterService; se reutilizan cash_registers/cash_movements, el pedido POS V65, su inventario/Kardex y su confirmación autorizada. No se crea otra venta ni se llama a pasarelas desde caja. Las nuevas cajas son SANDBOX y requieren GYMVIP_POS_SANDBOX_ENABLED; esta implementación no modifica la configuración del entorno. Las cajas anteriores quedan LEGACY_UNCLASSIFIED sin reclasificar o recalcular sus saldos.

El efectivo esperado es fondo inicial + ingresos EFECTIVO − egresos EFECTIVO. Yape, Plin, tarjeta y transferencia se presentan por separado y sus movimientos manuales son declaraciones, no prueba de cobro. Una declaración manual no paga un pedido. El fondo inicial no es una venta. Importes dentro de NUMERIC(12,2), hasta 9999999999.99, sin redondeo implícito; movimiento estrictamente positivo y apertura/contado no negativos. El egreso no deja efectivo esperado negativo.

Apertura, movimiento, contraasiento, asignación POS y cierre tienen requestId por actor y huella del contenido. La huella incluye ámbito, operación, datos y revisión; campos codificados con longitud para evitar concatenaciones ambiguas. Cada comando se bloquea y confirma en la misma transacción. Un reintento idéntico recupera el resultado original, que es una constancia de aquella operación, no una afirmación del estado actual. Se revalida el ámbito en la recuperación. Ediciones concurrentes rechazan revisión antigua. Aperturas serializadas por sede y un índice parcial impiden dos cajas SANDBOX abiertas. No se abre otra si existe una caja histórica abierta.

El arqueo exige efectivo contado explícito y motivo si difiere o se revisa una caja histórica. Nunca se completa el contado con el esperado. Para SANDBOX se contrasta saldo acumulado contra ledger antes de cerrar; una divergencia queda para conciliación, sin ajuste silencioso. Un contraasiento de gerente conserva el original manual y no puede repetirse ni revertir una venta POS. Auditoría conserva actor y motivo; no se registran contraseñas o secretos.

## Autorización y contratos

Prefijo /api/v1/finance/cash-registers, con organizationId/branchId; la sede es obligatoria y SUPER_ADMIN requiere empresa explícita. Lectura: payments.read y roles financieros admitidos. Escritura: payments.create y ADMIN_EMPRESA/GERENTE_GENERAL/GERENTE_SEDE/RECEPCION/CAJERO, con bandera de piloto. Se normalizan alias; GERENTE_SEDE conserva su sede principal incluso con rol corporativo adicional. SUPER_ADMIN consulta pero no opera; SOPORTE_PLATAFORMA queda excluido. Contraasiento y asignación de pedido requieren gerente autorizado; esta última añade orders.dispatch.

- GET raíz: {items, capabilities}; hasta 40 turnos con abiertas primero. Capacidades informan sandboxEnabled/canOperate/canReverse/canExport y no conceden privilegios. Las revisiones, fechas, entorno y diferencias son explícitos.
- GET /{id}: registro, hasta 200 movimientos recientes, totales de todos por método, indicador hasMore, número de POS pendientes y hasta 50 pedidos elegibles sin caja abierta. Un fallo de detalle no invalida el listado.
- POST /open: {requestId, openingPen, notes}.
- POST /{id}/movements: {requestId, expectedRevision, type: INGRESO|EGRESO, method: EFECTIVO|YAPE|PLIN|TRANSFERENCIA|TARJETA, amountPen, concept, reference}.
- POST /{id}/movements/{movementId}/reverse: {requestId, expectedRevision, reason}. Solo original CAJA_MANUAL sin contraasiento previo.
- POST /{id}/close: {requestId, expectedRevision, declaredCashPen, reason}. Cierre de caja abierta; motivo obligatorio con diferencia o revisión histórica.
- POST /{id}/pos-orders/{orderId}/assign: {requestId, expectedRevision, reason}. Pedido POS SANDBOX pendiente, con stock aún reservado/vigente, sin revisión financiera y de la misma sede; vínculo previo ausente o caja anterior cerrada. No cobra, no modifica stock y no reabre la caja anterior.
- GET /{id}/export: exige reports.export además de lectura. CSV de hasta 5000 movimientos; si excede el límite, rechaza sin truncar la descarga. Incluye entorno/código de caja, UTF-8, importes exactos y neutralización de fórmulas en textos. No imprime UUID de referencias internas o datos de contacto.

Los POST devuelven {requestId, registerId, movementId, status, revision}. 400: datos inválidos; 403: ámbito/rol/bandera; 404: entidad no disponible; 409: revisión, saldo, estado o comando incompatibles. Los tres POST antiguos de caja en /api/v1/enterprise/ops/cash-registers devuelven 409 y solicitan actualizar el formulario: se retira el camino sin identidad/arqueo explícito. El GET antiguo queda de lectura compatible; la nueva vista usa exclusivamente el contrato de finanzas.

## POS y conservación histórica

Crear un POS nuevo requiere caja SANDBOX abierta y vincula el comando a ella. Incrementa su revisión por la nueva dependencia, pero aún no registra dinero. Confirmar el efectivo exige importe exacto y caja vinculada abierta; el movimiento POS_SANDBOX único y el estado de pedido se confirman o revierten juntos. Preparación, ticket y retiro conservan sus flujos posteriores.

Cerrar caja con POS pendientes se advierte en detalle y confirmación. Su efectivo ya no podrá confirmarse en ese turno; el gerente puede asignar explícitamente un pedido todavía elegible al nuevo turno. Un pedido histórico sin vínculo no se asigna automáticamente. Pedidos pagados, vencidos, cancelados, de otra sede o bajo revisión no se reutilizan. No se reconstruyen ingresos históricos ni se representa un ajuste manual como reembolso de pasarela. Un pedido de importe no positivo requiere revisión y no genera un ingreso de efectivo ficticio.

## Web y límites pendientes

Modelo/política/puerto/casos de uso en domain; HTTP, validación de respuesta y descarga en data; composición en di; formularios MUI en presentation. Una operación incierta se conserva en sessionStorage por cuenta/empresa/sede/origen API, sin tokens ni contraseñas. Se recupera el mismo intento; no hay reenvío automático con otra identidad. Cambiar contexto desmonta el espacio y descarta respuestas previas. Los errores financieros de lectura se distinguen de lista vacía.

Este incremento no cierra toda la fase 3: CPE sigue pendiente de emisor/proveedor y aceptación real, sin presentar constancias internas como boleta o factura SUNAT. Conciliación de pasarelas y devoluciones conservan sus puertas externas; no se certifican por registrar caja. Las membresías conservan su desglose financiero separado y no se inventa un asiento de efectivo para cada pago histórico.

El asiento automático de este corte corresponde solo al POS de prueba vinculado. Pedidos de app u otros flujos mantienen su conciliación actual y no reciben un asiento de caja inventado. La integración unificada de todos los cobros y devoluciones sigue pendiente, incluida la prevención de doble registro frente a declaraciones manuales. El cajón no representa por sí solo el estado financiero completo de la empresa.

NO EJECUTADO: migración histórica, concurrencia/reintentos/cierre contra POS, límites monetarios, permisos/alias, vinculación de pedidos, CSV, UI390/1440/foco/estados parciales, unitarias/integración/builds/CI y entrega externa. Pruebas y consumidores de los POST retirados deben migrarse al nuevo contrato en la campaña final.
