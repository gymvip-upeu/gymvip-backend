# Revisión de cuarentena de devoluciones · V77

Estado: código local **NO VALIDADO** en `Desarrollo-de-gym-multiempresa`, 7 de diciembre de 2026. Continúa V76; requiere V68–V77 locales antes de publicar esta rama. No se aplicaron migraciones ni se ejecutaron pruebas/build/CI. La campaña queda al final por instrucción del propietario. No cambia flags, credenciales, recursos o cobros reales.

## Lote y decisiones

Cada línea `order_return_lines` de disposición `QUARANTINE` es un lote de devolución de prueba de su empresa, sede, producto y pedido originales. La recepción histórica permanece inmutable. El subledger V77 registra inspecciones físicas con acta, motivo, cantidad, actor y fecha UTC; muestra fechas Lima y referencias enmascaradas.

| Decisión | Saldo retenido | Stock vendible / Kardex |
| --- | --- | --- |
| `RELEASE` | Descuenta unidades | Una ENTRADA transaccional por revisión |
| `DISCARD` | Descuenta unidades | No incrementa stock |
| `RETAIN` | Conserva unidades | No vuelve a recibir ni descontar unidades |

Saldo retenido = originales − liberadas − dadas de baja. Cada inspección exige entero positivo dentro de ese saldo. Liberar requiere declarar inspección e integridad/sellado/vigencia aptos para venta; no es una certificación automática ni incluye lotes de proveedores u otras recepciones históricas. Se conserva publicación, estado y disponibilidad especial del suplemento; no se reactiva un producto oculto/inactivo.

## Contrato HTTP

Todas las rutas usan JWT, `Cache-Control: no-store`, `branchId` y contexto de empresa autorizado (`organizationId` explícito para SUPER_ADMIN). UUID es identificador de transporte; la interfaz muestra CUA/RET/REV cortos.

| Ruta | Permiso y resultado |
| --- | --- |
| `GET /api/v1/inventory/quarantine` | `inventory.read`; `state=OPEN|RESOLVED|ALL`, `query` hasta80 caracteres, `page`0–5000, `size`1–50; items/página/tamaño/hasNext |
| `GET /api/v1/inventory/quarantine/{id}` | `inventory.read`; lote/saldo/revisión/capacidad actual y últimas100 inspecciones/hasMore |
| `POST /api/v1/inventory/quarantine/{id}/reviews` | `inventory.read` + `inventory.adjust`, rol operativo autorizado y piloto SANDBOX habilitado; devuelve requestId/batchId/reviewId/revision |

POST: `requestId`, `expectedRevision` entero0–2147483646, `action`, `quantity` entero1–2147483647 dentro del saldo, `reason`8–500, `reference`8–100, `inspected=true`, `eligibleForSale=true` solo para RELEASE (false para los otros). Sin caracteres de control. No admite cambiar el cuerpo de un requestId. 400 indica datos inválidos; 403 permiso/ámbito insuficiente; 404 lote ajeno o ausente; 409 revisión, saldo, acta o producto que exige refrescar. Respuestas inciertas se recuperan con el mismo comando; no inventar otro movimiento.

## Roles y aislamiento

Lectura: gerentes, administrador de empresa, INVENTARIO histórico, COMPRAS, RECEPCION, CAJERO, AUDITOR_EMPRESA, CONTADOR y SUPER_ADMIN con el permiso. Escritura: ADMIN_EMPRESA, GERENTE_GENERAL, GERENTE_SEDE o INVENTARIO con ambos permisos y `GYMVIP_POS_SANDBOX_ENABLED=true`. No se habilitó esa bandera en este corte. Gerente de sede/INVENTARIO se limita a su sede principal, incluso combinado con otros roles. Se conservan alias históricos mediante PermissionCatalog. SUPER_ADMIN solo consulta este flujo; seleccionar empresa no concede operación diaria. SOPORTE_PLATAFORMA queda excluido. No se concede acceso a pagos para inspeccionar inventario.

## Transacción y trazabilidad

Comando por cuenta/requestId y huella con ámbitos/cuerpo; bloqueo de línea original, revisión y saldo; referencia/acción únicas por lote. El trigger impide editar/borrar inspecciones, exceder el saldo o registrar RELEASE sin su ENTRADA de producto/cantidad correctos. Liberar bloquea el suplemento original y actualiza stock/versión, Kardex, inspección, auditoría y resultado del comando en la misma transacción. El caso legado sin branch del producto solo admite el contexto central explícito ya existente. Un conflicto revierte el conjunto.

La tabla actual de devoluciones integra liberaciones/bajas posteriores sin duplicar cantidades clasificadas. Su historial conserva la disposición original. No se alteran cobro, devolución, valor físico recibido, deuda pendiente, entrega consumida, ticket o disputa financiera. Baja o liberación de calidad no resuelve dinero.

## Campaña final pendiente

NO EJECUTADO: migración V76→V77; rollback conjunto; duplicados/mismo ID con cuerpo diferente/acta repetida/dos inspectores; RETAIN reiterado sin consumir; límite y fracciones; Kardex/versión/publicación/estado; producto legado, ajeno o ausente; permisos/alias/combinados y ámbitos; consulta agregada sin fanout; resolución financiera inalterada; aislamiento de sesión/almacenamiento; lista útil ante fallo de detalle; confirmaciones y recuperación a390/1440; pruebas/build/CI/revisión independiente antes de commit o publicación.
