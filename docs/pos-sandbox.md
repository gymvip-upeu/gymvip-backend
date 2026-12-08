# Venta de mostrador de prueba

## Ampliación local V72 · pendiente de validación

El nuevo corte vincula cada venta POS a una caja SANDBOX abierta y aumenta su revisión al crear la dependencia. Crear pedido aún no ingresa efectivo. Confirmarlo exige el importe exacto y publica una sola entrada de caja junto al estado de pago, en la misma transacción. Una caja cerrada impide esa confirmación. Pedidos anteriores sin vínculo o vinculados a un turno cerrado requieren asignación explícita por gerente, motivo y revisión; nunca se inventa su caja ni su pago. Detalle y límites: [caja de prueba](cash-register-sandbox.md). Este cambio está local, sin pruebas/build/CI/despliegue nuevos.

`POST /api/v1/admin/orders/pos?organizationId&branchId` crea un pedido para un socio de la sede autorizada. No modifica su carrito móvil ni confirma un pago.

Recibe requestId UUID, clientId, hasta 50 productos únicos `{supplementId,quantity}` y notas de hasta 500 caracteres. Cada cantidad es un entero JSON entre 1 y 20. Se rechazan decimales, exponentes, cadenas numéricas y nulos antes de crear el pedido; no se truncan ni convierten silenciosamente. Precios, promociones, disponibilidad y reserva se resuelven en el servidor con el flujo existente de inventario y Kardex.

Exige orders.dispatch y payments.create, además de ADMIN_EMPRESA/ADMIN, GERENTE_GENERAL/GERENTE, GERENTE_SEDE, RECEPCION o CAJERO. El gerente de sede conserva su límite de asignación aun con un rol corporativo adicional. SUPER_ADMIN y SOPORTE_PLATAFORMA no adquieren operación de caja por seleccionar empresa.

GYMVIP_POS_SANDBOX_ENABLED es false por defecto. En el piloto sintético autorizado, el pedido usa EFECTIVO_MOSTRADOR, pago pendiente y entorno SANDBOX. No habilita pasarelas reales ni emisión fiscal. Confirmación de efectivo, preparación y retiro siguen siendo operaciones separadas y autorizadas.

V65 conserva el comando por actor/requestId y una huella del contenido. Insertar, bloquear, crear el pedido y asociar el resultado participan en una transacción. Reintentar el mismo comando recupera el pedido; reutilizar su referencia con otro contenido produce conflicto. El socio y el ámbito se revalidan también durante la recuperación.

La web conserva una solicitud incierta en sessionStorage por cuenta, empresa, sede y API. UUID y contenido quedan bloqueados hasta recuperar el mismo pedido. No se guardan tokens ni contraseñas; cerrar el diálogo conserva la solicitud.

Las pruebas unitarias y de interfaz no sustituyen PostgreSQL, concurrencia, despliegue o entrega externa. Consultar CI del HEAD del PR. Una constancia interna no acredita emisión CPE.
