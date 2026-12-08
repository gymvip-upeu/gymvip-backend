# Devoluciones y reportes app/POS · SANDBOX

Incremento local del 7 de diciembre de2026, rama `Desarrollo-de-gym-multiempresa`. Requiere V73/V74 y V75. Código **NO VALIDADO**; pruebas, migraciones, builds, CI y publicación diferidos al cierre. No se modificaron proveedores, secretos, flags, Azure/Vercel, Render o recursos cloud. No se ejecutan reembolsos externos durante este corte.

## Hechos de devolución

`order_payment_refunds` es inmutable y conserva una fila por devolución manual o incremento de devolución observado en el proveedor. La transacción bloquea pedido y pago; el trigger valida empresa, sede, medio, prueba y saldo acumulado, y aumenta `refunded_pen` y la revisión una sola vez por inserción válida. No modifica importe/identidad/prueba del cobro original. V75 no reconstruye históricos ni cambia cierres anteriores.

Manual: exige piloto habilitado, gerente autorizado, `payments.read`, `payments.refund` y `orders.dispatch`, sede efectiva (también en roles combinados), importe positivo exacto hasta dos decimales, revisión, motivo8–500, confirmación de entrega e identidad de intento. Referencia de devolución electrónica obligatoria y distinta del cobro original; referencia repetida dentro de empresa/medio se rechaza. Un comando por cuenta/requestId conserva huella y resultado originales. Repetirlo no entrega dinero ni crea un registro nuevo. La revisión impide aprobar dos veces con una pantalla obsoleta.

Efectivo: crea un egreso en el turno SANDBOX abierto de la sede, con saldo suficiente. Puede ser un turno posterior al cobro, pero no se reabre ni altera el turno cerrado anterior. Si se selecciona un egreso manual ya registrado, valida ámbito, turno abierto, importe/medio, referencia compatible, ausencia de vínculos/contraasientos y lo vincula sin restar dinero otra vez. Medios electrónicos no disminuyen efectivo; un egreso compatible previo también puede vincularse. Una declaración manual conocida por referencia bloquea un egreso automático duplicado; una declaración anónima no se deduce por importe y requiere revisión humana.

El pedido conserva una retención financiera para revisar entrega/inventario. Devolución completa cambia el pago a DEVUELTO; parcial conserva el pago original y el acumulado devuelto. Otra parcial solo es admisible cuando las revisiones existentes son las propias devoluciones manuales, sin revisión independiente. No hay reposición automática de inventario, entrega habilitada por devolución, borrado del cobro, nota de crédito fiscal o resolución automática del caso de inventario. Esas decisiones conservan su proceso y pruebas propias.

Proveedor: el circuito Orders existente verifica identidad/importe/moneda y estado. `OrderPaymentLedger.review` registra solo diferencias positivas de un acumulado verificado de la misma identidad. UNKNOWN, ACK, una solicitud o identidad distinta no acreditan devolución. Duplicados, acumulados iguales o menores no crean otro importe. Datos de devolución anteriores sin ledger se advierten sin inventar una fecha. No se añade otra ruta para llamar reembolsos de pasarela; la tarjeta no admite devolución manual.

Se encola un aviso PUSH al socio mediante `notification_outbox`, con clave estable por devolución. Reintentos no crean otro aviso del mismo hecho. Encolar no demuestra entrega real; FCM/permisos/dispositivo deben verificarse en la campaña final. No se enviaron avisos durante esta implementación.

## Contratos

Todos bajo `/api/v1/finance`, JWT, empresa/sede autorizadas, `branchId` obligatorio y empresa explícita para SUPER_ADMIN. SUPER_ADMIN/auditor consultan según permisos, sin adquirir operación diaria. SOPORTE_PLATAFORMA queda fuera.

- `GET /orders/{id}/refunds`, `payments.read`: resumen de pago/revisión/disponible, capacidades/motivo de bloqueo y100 registros recientes con hasMore. Referencias enmascaradas y códigosDEV/CAJ cortos; UUID solo en transporte interno.
- `GET /orders/{id}/refund-candidates?amountPen=…`, lectura/devolución/gestión de pedidos y gerente: hasta50 egresos manuales compatibles. Son candidatos, no prueba automática de identidad.
- `POST /orders/{id}/refunds`: `{requestId,expectedRevision,amountPen,reason,reference,existingMovementId,disbursementConfirmed}`. `existingMovementId` opcional; respuesta `{requestId,orderId,receiptId,refundId,amountPen,revision}`. Un resultado repetido es el original, no una reconstrucción del estado vigente.400 datos inválidos,403 autorización,404 ámbito/existencia,409 saldo/estado/huella/revisión/turno incompatible.
- `GET /order-reports`, `payments.read`+`reports.read`: `from`, `until` (Lima, máximo93 días), `source=ALL|APP|POS`, `method=ALL|EFECTIVO|YAPE|PLIN|TRANSFERENCIA|TARJETA`. Devuelve metadatos, totales, filas por día/origen/medio, advertencias de exclusión y capacidad de exportación. Sin truncamiento de agregados (máximo930 combinaciones).
- `GET /order-reports/export`: añade `reports.export`; CSV UTF-8, filtros aplicados y snapshot repetible. Todo el período, sin limitarse a la página visual; neutraliza fórmulas en textos. No incluye nombres, contactos, referencias completas o UUID. Consultas financieras y CSV usan no-store.

Caja detalle añade `refundLinked`; un movimiento ligado a devolución no admite reversión manual. Su CSV añade vínculo financiero y permite distinguirlo sin sumar un segundo egreso. V75 también protege hechos/vínculos contra alteración/borrado y contraasientos manuales sobre pagos/devoluciones ligados.

## Significado del reporte

Fecha del pago = registro del pago; fecha de devolución = registro/observación, en Lima. Suma una fila por pago y una por devolución, nunca movimientos de caja adicionales. Se distinguen devoluciones MANUAL_CONFIRMED y PROVIDER_OBSERVED. Cobros menos devoluciones puede ser negativo si la devolución pertenece a un cobro anterior. **No es utilidad, saldo de caja, liquidación bancaria ni CPE**; comisiones/neto se consultan en conciliación y no se inventan aquí.

La condición de revisión es la actual al generar el reporte, no un snapshot histórico reconstruido. `undatedRefundPen` es el acumulado actual del ámbito sin fecha de ledger, fuera del total del período. `unregisteredOrders`/`pendingOrders` se cuentan por fecha de pedido y no se convierten en ingresos. Exportación y JSON obtienen snapshots coherentes, pero una exportación posterior puede reflejar cambios posteriores. La web identifica el resultado mostrado ante filtros pendientes/fallidos y pagina25 agregados manteniendo totales de todo el período.

## Campaña final pendiente

Migración desde V74 e históricos con devoluciones previas; trigger transaccional y rollback conjunto; dos parciales concurrentes/cierre/vínculo/reversión; reintento idéntico y con cuerpo cambiado; referencia duplicada o del cobro original; importe mayor al saldo; caja sin efectivo/cerrada o de otra sede; manual anterior anónimo/referenciado; proveedor con acumulados repetidos/menores/parciales, identidad ajena/UNKNOWN; fechas Lima/UTC; agregados cruzando períodos y saldos negativos; reportes/exportes completos y fórmulas; rol/alias/roles combinados y sede ajena; cancelación/contexto/almacenamiento de intento, notificación solo una vez y entrega real, foco/modales/responsive390/1440, límites de capas/build/CI. No se ejecutaron estas comprobaciones todavía.
