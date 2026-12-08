# Cierre operativo tras devoluciones de app/POS · V76

Incremento local del 7 de diciembre de2026 en `Desarrollo-de-gym-multiempresa`. Requiere V73–V75. Código NO VALIDADO: pruebas, migraciones, builds, revisión visual, CI y publicación quedan para el cierre por instrucción del propietario. No se hicieron solicitudes externas, cobros, cambios cloud o de secretos.

## Decisiones explícitas

La reserva descuenta stock al checkout; entregar no descuenta otra vez. La devolución financiera no acredita qué unidades regresaron. V76 conserva decisiones (`order_return_settlements`), líneas físicas inmutables (`order_return_lines`) y comandos idempotentes (`order_return_commands`), sin borrar cobro, devoluciones o entrega original.

- `CANCEL_UNDELIVERED`: únicamente reembolso total y sin entrega consumida. Clasifica todas las unidades aún reservadas en RESTOCK/QUARANTINE/DISCARD. Cancela entrega e invalida ticket. Si la reserva ya estaba liberada, registra cierre sin volver a sumar unidades. No reconstruye cantidades históricas desconocidas.
- `CONTINUE_ADJUSTMENT`: ajuste comercial parcial manual, sin cancelar productos, con pago verificado/reserva vigente y sin revisión independiente. No mueve stock; retira el ticket anterior y vuelve a preparación para emitir uno nuevo por la ruta existente. Entrega todos los productos por el importe original menos la devolución registrada. No recalcula promociones ni simula cancelación parcial de líneas o nota fiscal.
- `RECEIVE_RETURN`: pedido ya entregado, recepción física explícita por producto y destino. Permite recepciones parciales sucesivas, cada una con acta/referencia distinta, sin superar las unidades compradas menos las ya clasificadas. RESTOCK incrementa vendible y Kardex; QUARANTINE/DISCARD conservan unidades y evidencia sin incrementar vendible. Cuarentena requiere su revisión posterior; no se vuelve vendible automáticamente.
- `NO_PHYSICAL_RETURN`: compensación sin recepción, sin movimiento de inventario, conservando la entrega consumida. No se inventan productos regresados por un importe devuelto.

Los importes de devolución deben tener desglose verificable en el ledger V75. No se deducen unidades desde dinero o descuentos. El cierre no devuelve dinero, modifica efectivo, emite CPE o realiza otra llamada al proveedor.

## Atomicidad, ámbitos y estados

La operación bloquea pedido/pago y consulta nuevamente observaciones después de cualquier espera. Productos se bloquean en orden estable, dentro de la sede original; el inventario legado sin sede solo se admite en su empresa/sede central explícitas y conocidas. Cantidades enteras positivas, máximo disponible por línea y controles de rango. Solo RESTOCK incrementa versión y registra ENTRADA con saldo anterior/nuevo. No publica ni activa un producto oculto/inactivo. Stock, líneas, ticket, auditoría, decisión y aviso se confirman o revierten juntos.

El mismo requestId/cuenta/contenido recupera el resultado original; contenido/revisión distintos se rechazan. Referencia de recepción repetida dentro de empresa se rechaza. Trigger de líneas limita el acumulado por producto y vincula cada reposición a un movimiento único de Kardex. Decisiones/líneas no admiten alteración o borrado. Nueva devolución financiera hace pendiente otra decisión; una observación financiera nueva no repone productos automáticamente.

Solo la retención propia de devoluciones manuales conocidas se libera, sin observaciones independientes ni operación de proveedor pendiente. El cierre físico de una devolución de pasarela no resuelve disputas o conciliación financiera. La entrega realizada y su ticket consumido se conservan; no habilita otra entrega.

Una decisión que libera la retención se vincula a la revisión actual del pago. Conciliación/reportes usan esa resolución explícita para no anunciarla como revisión pendiente, preservando las observaciones originales. Una observación/devolución nueva invalida esa correspondencia. Reembolso completo con cierre manual resuelto muestra `REFUNDED`; revisión independiente sigue teniendo prioridad. No se borra ni revierte el marcador histórico del registro.

Los caminos previos de cancelar/rechazar se restringen: rechazo solo sobre evidencia pendiente o efectivo aún no pagado, sin stock liberado/retención. Pago verificado/devuelto/entregado no pasa por rechazo; cancelación genérica no libera stock de un pedido reembolsado o retenido. Rechazar exige rol operativo de gerente, permisos de pago/pedido y sede efectiva; seleccionar empresa como SUPER_ADMIN no concede esa escritura.

## API y web

`GET /api/v1/finance/orders/{id}/return-closure`: JWT, `payments.read`, empresa/sede autorizadas; SUPER_ADMIN requiere empresa explícita. Devuelve pedido/pago/revisión, entrega/reserva/retención, cierre actual, modos permitidos/bloqueo, unidades acumuladas por producto y últimas50 decisiones (`hasMore`). Los contadores incluyen todo el historial.

`POST` sobre la misma ruta exige además `payments.refund`, `orders.dispatch`, `inventory.adjust`, piloto habilitado y gerente autorizado por empresa/sede (incluidos roles combinados). JSON `{requestId,expectedRevision,mode,reason,receivingReference,inspected,lines:[{itemId,disposition,quantity}]}`. Motivo8–500; referencia8–100 para recepción física; cantidades enteras sin coerción de decimales, hasta600 líneas. Respuesta `{requestId,orderId,receiptId,settlementId,revision}`. UUID solo interno, códigos RET cortos y referencias enmascaradas para operadores. Cabeceras no-store.400 datos,403 permiso,404 contexto/existencia,409 revisión/estado/huella/unidades/referencia incompatibles.

Web mantiene Clean Architecture (`domain/data/di/presentation`), MUI y tokens. El panel vive en devoluciones, con carga/error independientes, decisiones enumeradas, unidades numéricas y confirmación. Un intento incierto conserva su contenido por cuenta/empresa/sede/API/pedido; no reintenta con otra identidad. Dos operaciones activas del mismo detalle se bloquean entre sí. Se avisa al socio por outbox con una clave por cierre; preparación del aviso no prueba entrega FCM. No se enviaron avisos en este corte.

## Campaña final pendiente

Migración desde V75; dinero devuelto sin productos; cancelación total y reserva ya liberada; rechazo/cancelación antiguos sobre pagos verificados/devueltos/retenidos; cantidades de producto ajeno, decimales/negativas/exceso acumulado, recepción duplicada y cuerpo cambiado; dos cierres/recepciones/cierre frente a entrega QR/devolución nueva; stock/Kardex/versiones, producto oculto/inactivo o de otra sede, legado sin contexto válido; cuarentena/baja sin vendible; rollback integral y un aviso por hecho; ajuste parcial con ticket nuevo y rechazo del ticket anterior, entrega consumida intacta; revisión independiente/UNKNOWN de proveedor no liberada; estados/reportes actuales después del cierre y nueva observación; roles/alias/combinados, scope/sesión/reintento almacenado, UI390/1440/foco/transiciones, builds/CI. No se ejecutó esta campaña todavía.

Regla adicional del cierre V76: la recepción física puede registrarse aunque el dinero devuelto todavía no cubra el valor de las unidades recibidas/clasificadas, calculado con el precio final pagado. Esa diferencia mantiene la retención financiera; no se entrega dinero automáticamente ni se liquida la deuda por reponer stock. Detalle añade physicalValuePen/uncoveredValuePen y la decisión conserva el valor físico de su snapshot. Una devolución financiera posterior y su decisión correspondiente pueden completar el cierre. Probar recepción con importe insuficiente, saldo pendiente visible, reembolso posterior y resolución sin reponer otra vez.

Prevención de legado V76: una entrega histórica que ya figura con stock liberado, o un estado de pago incoherente con el cobro confirmado/devuelto, bloquea la reconstrucción automática y pide conciliación. Una reserva no entregada que ya se liberó se informa sin presentar sus cantidades ausentes del ledger nuevo como otra reposición pendiente. Incluir ambos casos en la campaña final; no se repararon datos históricos durante este corte.
