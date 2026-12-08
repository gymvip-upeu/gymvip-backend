# Conciliación de pedidos de app y POS

Incremento local del 7 de diciembre de 2026, rama `Desarrollo-de-gym-multiempresa`. Código **NO VALIDADO**, sin migraciones aplicadas, pruebas, build, CI o publicación de este corte. Las pruebas quedan para el cierre por instrucción del propietario.

## Registro y caja

V73 agrega `order_payment_receipts`: una fila por pedido SANDBOX e identidad de proveedor/referencia única por empresa. Guarda el importe exacto, origen app/POS, medio, prueba, referencia enmascarada y revisión. Hechos originales inmutables; los históricos `NOT_CLASSIFIED` no se reconstruyen ni reclasifican. V74 conserva comandos de vinculación por cuenta/requestId y su huella, y añade un índice por sede/fecha/id.

Las confirmaciones manual y de proveedor reutilizan `OrderPaymentLedger` dentro de la transacción del pedido, bajo bloqueo de su fila. Se distinguen `COUNTER_CONFIRMED` (efectivo), `STAFF_REVIEWED` (evidencia manual) y `PROVIDER_VERIFIED` (adaptador autorizado). No se crea otro pago por una respuesta perdida, webhook repetido o nueva aprobación del mismo pedido. Una identidad o importe contradictorio genera conflicto/revisión. UNKNOWN, un callback recibido o una evidencia subida no confirman un pago.

Solo los nuevos pedidos manuales creados con la bandera existente `GYMVIP_POS_SANDBOX_ENABLED` se etiquetan SANDBOX; no se cambia la bandera mediante este incremento. Crear un pedido reserva stock y no ingresa dinero. Aprobar efectivo de app usa el único turno SANDBOX abierto de su sede; POS conserva su turno asignado. El movimiento y la confirmación se confirman o revierten juntos. Caja cerrada, movimiento incompatible o reserva expirada impiden esa confirmación.

Si el ingreso ya existe, `existingCashMovementId` permite vincularlo en la aprobación: mismo ámbito, turno abierto SANDBOX, método/importe exactos, origen manual, sin vínculo o contraasiento anterior. Una referencia no vacía debe corresponder al pedido o pago. El efectivo esperado **no se incrementa** al vincular. Un manual referenciado al pedido bloquea el asiento automático aunque su importe sea distinto: debe revisarse, no acumularse.

Para medios electrónicos no se genera ingreso de efectivo. El gerente puede vincular después una declaración manual compatible al pago registrado sin añadir dinero. La coincidencia de importe por sí sola no prueba identidad; los movimientos sin referencia requieren selección y comprobación humana. No es posible detectar automáticamente toda declaración anónima como duplicado: la interfaz advierte y ofrece movimientos compatibles. Las restricciones únicas protegen pedidos/identidades/vínculos conocidos; la campaña final debe comprobar carreras entre caminos manual y automático.

La caja y el registro de pago son perspectivas del mismo ingreso, no dos ingresos sumables. Los movimientos ligados no admiten reversión manual ni alteración/borrado de sus hechos financieros. Devoluciones/disputas conservan el ingreso original, lo marcan en revisión y solo añaden importe devuelto cuando la identidad de proveedor coincide. No hay reembolso externo, ajuste de caja, liquidación bancaria ni emisión CPE nueva desde esta vista. Una devolución pendiente es revisión; no se inventa un egreso ni una comisión cero.

## API y permisos

Base `/api/v1/finance/order-reconciliation`, JWT y `payments.read`; `branchId` obligatorio y `organizationId` explícito para SUPER_ADMIN. Consulta por empresa/sede autorizadas, sin inventar contexto. Roles canónicos/alias corporativos, gerente de sede, recepción, cajero, auditor, contador y SUPER_ADMIN según permisos; SOPORTE_PLATAFORMA queda fuera. SUPER_ADMIN consulta y no obtiene operación diaria.

- `GET /`: filtros `from`, `until` (fecha de pedido en Lima; máximo 93 días), `state`, `source`, `query` (número de pedido, hasta 40 caracteres), `page` y `size` (1–50). Respuesta `{items,page,size,hasNext}`, orden estable fecha/id. No suma totales parciales como si fueran toda la empresa.
- `GET /{id}`: `{item,reviews}` con registro, prueba, importe, estado, referencia enmascarada, código corto de caja y últimas 30 observaciones. Comisión/neto solo si el snapshot informado corresponde a la misma identidad y ambos suman el importe; si no, permanecen pendientes. UUID se usa internamente en transporte, no se imprime al operador.
- `GET /{id}/manual-candidates`: añade `orders.dispatch`; hasta 50 ingresos manuales compatibles y sin usar, del ámbito/turno autorizado. No selecciona automáticamente por importe.
- `POST /{id}/link-manual`: añade `payments.create`, `orders.dispatch`, piloto habilitado y gerente corporativo/de sede autorizado. JSON `{requestId,movementId,expectedRevision,reason}`; motivo 5–250 caracteres. Respuesta `{requestId,orderId,receiptId,movementId,revision}`. Mismo intento/contenido recupera el resultado; contenido distinto o revisión obsoleta devuelve conflicto. Gerente de sede permanece en su sede incluso con roles combinados.

`POST /api/v1/admin/orders/{id}/approve-payment` conserva `{verifiedAmountPen,notes}` y añade `existingCashMovementId` opcional. Exige importe exacto, sede efectiva, `payments.read`, `payments.create`, `orders.dispatch` y rol operativo autorizado; SUPER_ADMIN/SOPORTE no realizan esa operación. La tarjeta solo se confirma por verificación del proveedor. La web envía el contexto explícito y conserva el cuerpo original ante resultado incierto.

Estados del registro: PENDING, RECORDED, REVIEW, UNRECORDED (verificado sin registro común), UNCLASSIFIED (histórico) y UNPAID_FINAL. REVIEW tiene prioridad sobre un pago previamente verificado. Errores 400/403/404/409 no se representan como lista vacía.

## Campaña final pendiente

Migraciones desde esquema existente, rollback de confirmación/asiento, callbacks/aprobaciones concurrentes, identidad repetida entre pedidos y empresas, importe cambiado, caja cerrada, aprobación frente a cierre/reversión/vinculación, manual previo con referencia/importe correcto e incorrecto, doble vínculo, reintento con respuesta perdida y otra sesión/sede, aliases/roles combinados, historial sin reconstrucción, UNKNOWN/pending/rejected, devolución parcial/total/disputa y comisión ausente. Verificar UI a 390/1440, foco/modales, builds, contratos, seguridad y CI del HEAD antes de PR/publicación. No ejecutar cobros reales. Sin servicios nuevos ni cambio de presupuesto US$25/mes.
