# GYM VIP · Backend API

Núcleo REST bajo `/api/v1`. Valida la empresa, sede, rol y recurso antes de ejecutar operaciones. Persiste las transacciones y expone a frontend, móvil y landing los contratos que les corresponden.

| Área | Responsabilidad |
| --- | --- |
| Identidad | JWT, sesiones, MFA y recuperación. Resuelve el ámbito de cuentas heredadas con su empresa o sede persistida. |
| SaaS | Solicitud B2B, consulta de RUC con caché y límites, aprobación idempotente, alta directa, licencias e invitación de un uso. V61 amplía el expediente y la activación. El solicitante define su contraseña. |
| Operación | Sedes con códigos de servidor, designación auditada de gerentes, personal, socios, membresías, asistencia QR, agenda, clases y rutinas. |
| Comercio | Catálogo, stock y Kardex por sede, carrito, pedidos, reservas, conciliación y retiro. Mercado Pago Orders en sandbox y proveedor alternativo según configuración. |
| Datos | Plantillas y carga XLSX por ámbito, incluida afiliación empresarial, personal e inventario inicial de suplementos. Exportación paginada y auditada de miembros, personal, stock, activos fijos y Kardex de suplementos según los permisos de cada rol. |
| Integraciones | RUC/DNI, avisos, outbox, monitoreo y coordinación de correo, Meta y push con controles por canal. |

## Código y persistencia

- Java 21, Spring Boot 3.5.16 y Maven Wrapper. `pom.xml` fija las versiones exactas.
- `controller` y `dto` contienen los contratos HTTP. `service` contiene la coordinación de casos de uso y transacciones. `repository` y `entity` contienen persistencia. `security` resuelve autenticación, autorizaciones y ámbitos. `integration` aísla proveedores.
- PostgreSQL con Flyway. Las migraciones viven en `src/main/resources/db/migration/`. Usa cambios aditivos y prueba la actualización de esquema con datos sintéticos.
- `infra/azure/` contiene plantillas y operadores de despliegue. `infra/monitoring/` mantiene configuración de métricas. La provisión, publicación y validación real de cada canal tienen evidencias propias.

El núcleo es un servicio Spring transaccional. PostgreSQL es la fuente de empresa, sede, afiliación, inventario y pedidos. Los adaptadores de proveedores aíslan consulta fiscal y pagos del flujo de dominio. La API encola avisos mediante outbox y se comunica con el servicio separado de correo y WhatsApp. Web pública, portal React y móvil consumen superficies REST autorizadas. Los permisos se comprueban en servidor para cada ámbito y operación.

Flyway V61 agrega el alta y la activación B2B. V62 enlaza un lote global con su expediente aprobado. V63 registra designaciones de gerente por sede. El stock inicial se registra una vez por producto y sede y conserva el saldo e historial anteriores. El enlace de invitación apunta a `/activar-empresa` de la landing autorizada.

## Desarrollo y pruebas

```powershell
.\mvnw.cmd test
.\mvnw.cmd package
.\mvnw.cmd spring-boot:run
```

La suite de integración de CI usa PostgreSQL sintético. Para ejecutarla fuera de CI, configura la conexión y `TEST_DB_SCHEMA` para una base de pruebas aislada. La configuración privada va en el entorno local, en secretos de CI o en Key Vault. Para el B2B, `COMPANY_ACTIVATION_URL` debe apuntar al origen autorizado de la landing, con ruta `/activar-empresa`. La configuración de canales se consulta en el perfil activo y las plantillas de entorno.

## Alcance de publicación

La API conserva cobros reales apagados para el piloto. El ticket QR y la constancia interna tienen funciones distintas. La emisión tributaria SUNAT requiere su proveedor y pruebas propias. La existencia de un handler o control de salud no acredita entrega de mensajes, conciliación real ni migración aplicada.

El PR #39 quedó integrado en `develop` como `d2df3be`. Su SHA `efe2fa6` aprobó 1029 pruebas en PostgreSQL sintético, incluidas exportaciones por rol, B2B y compra digital simulada hasta retiro. Esta revisión está en el piloto Azure con Flyway V63. El PR #41 añade activos fijos y movimientos del Kardex de inventario. La exportación usa la sede registrada en el movimiento y verifica que coincide con la del producto. Incluye fecha UTC, cantidad con signo y saldo posterior. Cada página queda auditada y omite el correo del operador y la justificación libre. POS de mostrador, emisión fiscal y validación con proveedores externos siguen pendientes. [CI de integración](https://github.com/gymvip-upeu/gymvip-backend/actions/runs/47173158140)

## Ecosistema y ramas

| Componente | Repositorio |
| --- | --- |
| API REST | [gymvip-backend](https://github.com/gymvip-upeu/gymvip-backend/tree/develop) |
| Portal | [gymvip-frontend](https://github.com/gymvip-upeu/gymvip-frontend/tree/develop) |
| App móvil | [gymvip-mobile](https://github.com/gymvip-upeu/gymvip-mobile/tree/develop) |
| Comunicaciones | [gymvip-ms-comunicaciones](https://github.com/gymvip-upeu/gymvip-ms-comunicaciones/tree/develop) |
| Web pública | [gymvip-publico](https://github.com/gymvip-upeu/gymvip-Landing-Page/tree/develop) |

Este README corresponde a `Desarrollo-de-gym-multiempresa`. Los cambios se revisan por PR hacia `develop`. Para una entrega, consulta CI del mismo SHA y evidencia del entorno. En el espacio de trabajo integrado, `../documentos/` contiene las reglas, API, arquitectura, pruebas e historial.


## Fase 0 · Traslados, POS y validación de sedes

La rama de trabajo `Desarrollo-de-gym-multiempresa` incorpora [traslados de membresía](docs/membership-transfers.md) con política explícita por plan, solicitud idempotente y decisión autorizada que conserva fechas e importes. V64 agrega solicitudes, revisión de política y avisos de ámbito coherente. Los planes heredados conservan traslados deshabilitados hasta decisión expresa.

La [venta POS sandbox](docs/pos-sandbox.md) crea un pedido de efectivo pendiente para un socio de la sede, con precios del servidor y comandos durables por actor/requestId (V65). Está deshabilitada por defecto y no activa pagos reales ni CPE. La reserva, preparación, retiro y constancia mantienen estados separados.

El alta de sede rechaza aforos explícitos fuera de 1–100000 y valores decimales, antes de persistir; omitir el valor conserva el default previo. Se conservan los códigos externos y su normalización. Estos cambios locales requieren el CI del HEAD de su PR y la verificación de migraciones después del despliegue. Las pruebas focales aprobadas no sustituyen PostgreSQL, concurrencia ni pruebas externas de proveedor.

## Manifiesto de actualización Android

La rama incorpora V66 para registrar la APK20 verificada en el manifiesto público, con actualización opcional y mínimo soportado1. Conserva versiones anteriores y desactivaciones; conflictos de metadatos o variantes ambiguas detienen la migración. Consulta [el contrato y sus límites](docs/android-release-manifest.md). La existencia de la migración no acredita que Azure ya la haya aplicado; se comprueba después del despliegue.

## Portal opcional de mismo origen

El [adaptador del portal](docs/portal-runtime.md) valida un paquete frontend e inventario SHA-256 y separa las páginas HTML de la API protegida. Permanece desactivado por defecto. El operador de imagen permite seleccionar un artefacto frontend de CI por SHA, verificar su procedencia y ZIP, incorporarlo mediante un perfil Jib opt-in y registrar ambos commits. La publicación y su URL se comprueban por separado; Vercel conserva su despliegue. Se mantiene salud JSON, permisos REST y cobros reales desactivados, reutilizando la aplicación Azure existente.

## Fase 1 · Derechos del plan y prueba

La [política de licencias de prueba](docs/saas-trial-policy.md) centraliza la duración inicial predeterminada de14 días desde el alta de la licencia y prohíbe auto-renovación en TRIAL. El aprovisionamiento hereda los límites del plan, conservando la cantidad estimada de sedes en la solicitud. V67 protege la renovación también en PostgreSQL; no altera fechas, importes ni límites históricos aceptados. La consulta pública `/api/v1/public/saas-trial-policy` no crea empresas ni activa cobros. La aprobación y la activación del contacto siguen siendo obligatorias. Este incremento requiere CI del HEAD y publicación por separado; no certifica demo, prueba autónoma ni toda la fase comercial.
