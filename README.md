# GYM VIP · Backend API

Núcleo REST bajo `/api/v1`. Valida la empresa, sede, rol y recurso antes de ejecutar operaciones. Persiste las transacciones y expone a frontend, móvil y landing los contratos que les corresponden.

| Área | Responsabilidad |
| --- | --- |
| Identidad | JWT, sesiones, MFA y recuperación. Resuelve el ámbito de cuentas heredadas con su empresa o sede persistida. |
| SaaS | Solicitud B2B, consulta de RUC con caché y límites, aprobación idempotente, alta directa, licencias e invitación de un uso. V61 amplía el expediente y la activación. El solicitante define su contraseña. |
| Operación | Sedes, personal, socios, membresías, precios, constancias internas, asistencia con QR, agenda, clases y rutinas. |
| Comercio | Catálogo, stock y Kardex por sede, carrito, pedidos, reservas, conciliación y retiro. Mercado Pago Orders en sandbox y proveedor alternativo según configuración. |
| Datos | Carga XLSX con previsualización, validación por ámbito, confirmación e historial. Exportes operativos, de reportes y resumen de portabilidad. |
| Integraciones | RUC/DNI, avisos, outbox, monitoreo y coordinación de correo, Meta y push con controles por canal. |

## Código y persistencia

- Java 21, Spring Boot 3.5.16 y Maven Wrapper. `pom.xml` fija las versiones exactas.
- `controller` y `dto` contienen los contratos HTTP. `service` contiene la coordinación de casos de uso y transacciones. `repository` y `entity` contienen persistencia. `security` resuelve autenticación, autorizaciones y ámbitos. `integration` aísla proveedores.
- PostgreSQL con Flyway. Las migraciones viven en `src/main/resources/db/migration/`. Usa cambios aditivos y prueba la actualización de esquema con datos sintéticos.
- `infra/azure/` contiene plantillas y operadores de despliegue. `infra/monitoring/` mantiene configuración de métricas. La provisión, publicación y validación real de cada canal tienen evidencias propias.

## Desarrollo y pruebas

```powershell
.\mvnw.cmd test
.\mvnw.cmd package
.\mvnw.cmd spring-boot:run
```

La suite de integración de CI usa PostgreSQL sintético. Para ejecutarla fuera de CI, configura la conexión y `TEST_DB_SCHEMA` para una base de pruebas aislada. La configuración privada va en el entorno local, en secretos de CI o en Key Vault. Para el B2B, `COMPANY_ACTIVATION_URL` debe apuntar al origen autorizado de la landing, con ruta `/activar-empresa`. La configuración de canales se consulta en el perfil activo y las plantillas de entorno.

## Alcance de publicación

La API conserva cobros reales apagados para el piloto. El ticket QR y la constancia interna tienen funciones distintas. La emisión tributaria SUNAT requiere su proveedor y pruebas propias. La existencia de un handler o control de salud no acredita entrega de mensajes, conciliación real ni migración aplicada.

## Ecosistema y ramas

| Componente | Repositorio |
| --- | --- |
| API REST | [gymvip-backend](https://github.com/gymvip-upeu/gymvip-backend/tree/develop) |
| Portal | [gymvip-frontend](https://github.com/gymvip-upeu/gymvip-frontend/tree/develop) |
| App móvil | [gymvip-mobile](https://github.com/gymvip-upeu/gymvip-mobile/tree/develop) |
| Comunicaciones | [gymvip-ms-comunicaciones](https://github.com/gymvip-upeu/gymvip-ms-comunicaciones/tree/develop) |
| Web pública | [gymvip-publico](https://github.com/gymvip-upeu/gymvip-Landing-Page/tree/develop) |

Este README corresponde a `Desarrollo-de-gym-multiempresa`. Los cambios se revisan por PR hacia `develop`. Para una entrega, consulta CI del mismo SHA y evidencia del entorno. En el espacio de trabajo integrado, `../documentos/` contiene las reglas, API, arquitectura, pruebas e historial.
