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

## Fase 2 · Implementación en curso

El incremento de [reservas y lista de espera](docs/class-reservations-waitlist.md) amplía la cola existente con posición, prioridad de candidatos elegibles, protección de reintentos, rechazo de horarios confirmados superpuestos y cancelación de clases futuras con revisión/motivo y auditoría (V71). Conserva historial y avisos sin cobros ni devoluciones automáticas. Código local pendiente de pruebas, build, CI y despliegue.

El corte local incorpora [configuración multidisciplina](docs/multidiscipline-configuration.md), con seis tipos de negocio por empresa, revisión optimista y auditoría (V68). También añade [espacios por sede](docs/training-spaces.md), código generado y aforo, vinculados opcionalmente a clases con comprobación transaccional de superposición (V69). Las clases históricas y sus reservas/listas de espera se conservan.

Por instrucción del propietario, las pruebas, compilación y revisión de este corte nuevo quedan para el final. Este código local no hereda la aprobación de CI del PR46 anterior y no está desplegado en Azure. No se activan pagos reales ni se crean servicios.

El nuevo bloque de [modalidades de membresía](docs/membership-access-modalities.md) añade planes familiares, estudiantiles y por sesiones con condiciones versionadas (V70). Incluye beneficiarios por período, acreditación estudiantil con revisión humana y saldo/ledger de sesiones ligado a asistencia manual y QR. Cotización, cobertura y reservas consumen las reglas de la versión contratada. Los precios no se deducen de la modalidad y no se activan cobros reales. Este bloque sigue local y sin validar: pruebas y builds diferidos al cierre.

## Fase 3 · Caja y POS en implementación

El corte local incorpora [caja, arqueo y POS](docs/cash-register-sandbox.md), con idempotencia, revisión, separación del efectivo, cierre con contado obligatorio, contraasientos manuales y exportación autorizada. V72 conserva los saldos históricos sin reclasificarlos. Las ventas POS nuevas se vinculan a caja SANDBOX y la confirmación de efectivo registra un solo ingreso transaccional; pedidos pendientes anteriores requieren asignación explícita de gerente. Los POST antiguos de caja sin identidad/arqueo se retiran con 409. Código NO VALIDADO, sin pruebas/build/CI/publicación de este corte, cobros reales o recursos nuevos. Emisión fiscal sigue pendiente de proveedor habilitado y evidencia propia.

## Fase 3 · Conciliación app y POS en implementación

El [registro común de pedidos](docs/order-reconciliation-sandbox.md) añade V73/V74: una confirmación por pedido e identidad de pago por empresa, pruebas diferenciadas para efectivo/evidencia/proveedor, vínculo a movimientos manuales sin sumar el importe de nuevo y revisiones de devoluciones/disputas sin borrar el ingreso original. El endpoint /api/v1/finance/order-reconciliation ofrece filtros por empresa/sede, páginas, detalle y vinculación idempotente para gerentes autorizados. SUPER_ADMIN consulta sin adquirir operación diaria; UNKNOWN sigue sin confirmar pago.

Los históricos no se reconstruyen y los medios electrónicos no inflan el cajón. No añade dependencias, recursos cloud, cargos externos o emisión CPE. Este incremento permanece local NO VALIDADO, sin aplicar migraciones, pruebas, build, CI, commit o despliegue: la campaña está diferida al cierre.

## Fase 3 · Devoluciones y reportes app/POS en implementación

[Devoluciones y reportes](docs/order-refunds-and-reports.md) añade V75: hechos inmutables dentro del saldo del pago, intento/revisión para devoluciones manuales de prueba y vínculo a egresos anteriores sin descontar otra vez. Las observaciones del circuito Orders existente registran solo incrementos verificados; no hay otro emisor de reembolsos ni confirmación por UNKNOWN. El cobro original se conserva y entrega/inventario siguen bajo revisión; no se emiten notas fiscales automáticamente.

La API ofrece resumen/historial/candidatos de devolución y reporte/CSV por empresa, sede, período, origen y medio, con permisos por rol. El informe suma pagos/devoluciones una vez y separa históricos sin fecha de ledger, comisiones pendientes y liquidación bancaria. No añade recursos/dependencias o cobros reales. Código local NO VALIDADO: migraciones, pruebas, builds, CI y publicación permanecen diferidos al cierre. No hay entrega real de notificaciones verificada por preparar outbox.

## Fase 3 · Cierre de entrega e inventario en implementación

El [cierre operativo de devoluciones](docs/refund-delivery-inventory-closure.md) agrega V76: decisión revisada por gerente, comando idempotente, unidades limitadas a las compradas, reposición/Kardex y destinos de cuarentena/baja sin incrementar vendible. Diferencia cancelación total sin entrega, ajuste parcial comercial con ticket nuevo, recepción física y compensación sin productos. Conserva pago/devoluciones/entrega consumida y no realiza otro reembolso. Las revisiones de proveedor siguen independientes.

Conciliación/reporte reconocen resolución explícita de la revisión actual; reembolso completo resuelto muestra REFUNDED. Rechazo/cancelación genéricos no liberan stock de pagos confirmados/devueltos/retenidos. No recursos/dependencias nuevos, cobros o notas fiscales automáticas. Código local NO VALIDADO; migraciones, pruebas, builds, CI y publicación aplazados al cierre.

Regla adicional del cierre V76: la recepción física puede registrarse aunque el dinero devuelto todavía no cubra el valor de las unidades recibidas/clasificadas, calculado con el precio final pagado. Esa diferencia mantiene la retención financiera; no se entrega dinero automáticamente ni se liquida la deuda por reponer stock. Detalle añade physicalValuePen/uncoveredValuePen y la decisión conserva el valor físico de su snapshot. Una devolución financiera posterior y su decisión correspondiente pueden completar el cierre. Probar recepción con importe insuficiente, saldo pendiente visible, reembolso posterior y resolución sin reponer otra vez.

## Fase 3 · Inspecciones de cuarentena en implementación

[Revisión de cuarentena](docs/inventory-quarantine.md) añade V77 sobre líneas de devolución originales: liberar unidades inspeccionadas, dar de baja o mantener retenido sin contarlas otra vez. Comandos/revisión/acta y saldo por lote; liberación actualiza stock/versión y Kardex transaccional, preservando publicación y estado. Inventario autorizado no necesita permisos de pagos; SUPER_ADMIN solo consulta este flujo y los ámbitos siguen explícitos. Los destinos actuales en devolución reflejan salidas posteriores; el historial y revisión financiera no cambian.

Código local NO VALIDADO en Desarrollo-de-gym-multiempresa. Migraciones, pruebas/build/CI y publicación al cierre; no recursos/dependencias, flags o cobros reales nuevos. Contrato y campaña pendientes descritos en el documento enlazado.

## Fases 3–5 · Control operativo y modalidades propias (local)

[Contrato y límites](docs/operations-analytics-and-own-access.md): /api/v1/analytics/operations agrega comparación de sedes, mapa de asistencia, colas actuales y flujos de pedidos SANDBOX sin duplicar caja; proyección financiera/inventario según permisos. La asistencia histórica usa sede actual del miembro, sin inventar ubicación física. Dashboard obtiene la semana con una consulta agrupada; latencia aún no medida.

GET /api/v1/member-app/membership-access proyecta modalidades, saldo de sesiones y condición de beneficiario de la cuenta propia; excluye evidencias y datos familiares. Conserva capas controller/service/repository/security, Clock y no-store. No hay migración/dependencia nueva en este bloque; requiere V70–V77 locales. Emisión fiscal y liquidación bancaria permanecen sin proveedor/evidencia; no se simulan.

Código NO VALIDADO en Desarrollo-de-gym-multiempresa. Pruebas/build/CI/revisión/PR/publicación al final; cobros reales y recursos nuevos desactivados. Las fases completas no se certifican por estos endpoints.

## CRM/fidelización · incremento local V78–V79

CRM contextual con tareas renovación/asistencia/general, responsable creador, propios/equipo autorizado e historial. API /api/v1/crm/followups para consultas/candidatos/detalle/comandos. Sin borrar/reabrir. SUPER/auditor consultan; recepción/caja propias, gerentes su ámbito. Traslado oculta ficha nueva y permite cancelar histórico sin tocar destino.

LoyaltyService centraliza consentimiento/saldo/ajustes enteros con idempotencia/revisión/auditoría. Personal /api/v1/loyalty/clients; socio exclusivo /api/v1/member-app/loyalty. Sin autoasignar puntos o cambiar marketing/stock/pagos. Históricos anómalos requieren revisión. Legacy loyalty409: publicar backend/web coordinados tras validar. Código NO VALIDADO en Desarrollo-de-gym-multiempresa, V78/V79 no aplicadas; pruebas/build/CI/PR/publicación al cierre. Sin dependencias/infraestructura/cobros nuevos. Plan: ../documentos/GYM-VIP-V7/PLAN_CRM_FIDELIZACION_MOVIL.md.

## Campañas CRM/progreso · local V80

API /api/v1/crm/campaigns: gerentes autorizados preparan/revisan audiencia/publican/cancelan campañas IN_APP; SUPER/auditor consultan. Consentimiento CRM_IN_APP_V1 propio por sede, defaultfalse, separado de puntos/WhatsApp. Snapshot de audiencia hasta250 con revisión de consentimiento, caducidad/historial y comandos idempotentes; revocar/reaceptar no resucita publicaciones. Sin cron/outbox/correos/WhatsApp/push o lecturas acreditadas.

LoyaltyProgress calcula tramos0/500/2000 con acumulado, detecta discrepancias de nivel sin corregir datos. Summary propia incluye preferencias/novedades; personal solo progreso. No premios/canjes/cobros. V80/código NO VALIDADOS; pruebas/build/CI/publicación al cierre, sin recursos nuevos. Plan y contratos: ../documentos/GYM-VIP-V7/PLAN_CAMPANAS_PROGRESO.md.

## Beneficios y personalización · local V81

Catálogo de servicios/experiencias de sede definido por gerentes; borrador editable, activo inmutable e inactivo terminal. API /api/v1/loyalty/benefits y benefit-requests: permisos/capacidades y cumplimiento o reintegro declarado con historial. Cliente exclusivo /api/v1/member-app/loyalty-benefits: preferencias de categorías/orden/filtro, catálogo e historial con páginas independientes, solicitud con puntos y cancelación pendiente.

Comparte ledger/revisión de puntos; cupo y débito/reintegro atómicos, idempotencia y eventos inmutables. Reintegro no aumenta lifetime/tier. Guardas de sede/empresa/supresión y traslado interno; no red interempresa o reparación automática de historia legacy. Sin dinero, productos/Kardex/CPE, agenda o envíos externos. V81 no aplicada y código NO VALIDADO; pruebas/build/revisión/CI/publicación al final. Plan: ../documentos/GYM-VIP-V7/PLAN_BENEFICIOS_PERSONALIZACION.md.

### Agenda y avisos de beneficios V82 · local, NO VALIDADO

Agenda opcional ligada a solicitudes V81: responsable de sede, intervalo Lima, revisiones/intento recuperable, conflictos entre citas de beneficios, historial y cierre transaccional. Avisos internos al socio/operación/asignado con política única para lista/contador/read/archive; plataforma/soporte excluidos y operador/asignado deduplicados. Spring Controller/Service/Access/Audience/Notice, JdbcTemplate/Audit/Clock y migración aditiva V82. No escribe puntos/dinero desde agenda ni certifica calendario global/entrega externa. Contratos y campaña en documentos/GYM-VIP-V7/PLAN_AVISOS_AGENDA_BENEFICIOS.md (documentación central del workspace). Migración/pruebas/build/CI/PR/despliegue pendientes de cierre; sin variables/servicios/SKU nuevos o cobros reales.

### Horarios integrados V83 · código local NO VALIDADO

OperationalSchedule coordina por empresa las citas de beneficios, altas de clase/reservas/promociones, turnos e importación CLASES. Turno real contenedor como disponibilidad; clase/cita/reserva confirmada como ocupación; límites semiabiertos y comparación Lima/UTC. Advisory xact gate antes de locks y escrituras READ_COMMITTED. StaffShiftSchedulingService valida alta/nocturnos/solapes y audita; no nuevos permisos por turno. V83 agrega índices y CHECK NOT VALID sin reescribir legacy. Preview autorizado de disponibilidad antes de confirmación; códigos SCHEDULE_* sin datos de terceros. Plan central documentos/GYM-VIP-V7/PLAN_INTEGRACION_HORARIOS.md. Sin pruebas/migración/build/CI/PR/publicación nuevas, proveedores/dependencias/recursos o cobros reales. Edición/cancelación de turnos, reprogramación de clase y calendarios externos no añadidos.


### Reprogramación y cambios de turnos V84 · local NO VALIDADO

ClassReservationsService reprograma clases futuras conservando reservas/espera y verificando membresía, cruces, turno y sala; StaffShiftSchedulingService edita/cancela turnos conservando compromisos cubiertos. OperationalSchedule comparte gate READ_COMMITTED por empresa antes de locks; ScheduleChangeJournal conserva intento/huella/revisión e historial inmutable. Controllers exponen reschedule/commands y schedule-history por ámbito/permiso. ScheduleChangeNoticeService agrega avisos asignados a la bandeja, clase versiona eventos de participantes y reutiliza outbox; entrega externa no acreditada. V84 pendiente, sin consumo de puntos/pagos/stock o movimiento de citas. Web coordinada tras campaña final. Plan central documentos/GYM-VIP-V7/PLAN_CAMBIOS_HORARIOS.md. Sin pruebas/build/migración/revisión/CI/commit/PR/publicación nuevas, cobros reales o recursos nuevos.


### Avisos de horarios móvil · código local NO VALIDADO

GET /api/v1/member-app/inbox/{id}/schedule proyecta el cambio V84 y el recurso actual para su destinatario autorizado: socio de reserva propia/sede actual o personal todavía asignado. Read-only REPEATABLE_READ/no-store, sin marcar leído o alterar citas/reservas. Ventanas anterior/anunciada/actual con offsetLima o ausencia si legado inválido, sin snapshots/actor/notas en DTO. Categoría HORARIO sobre eventos existentes conserva IDs/contador, sin nueva migración/outbox. Plataforma/soporte excluidos; traslado/reasignación no concede detalle actual por conservar un aviso histórico. Requiere V84 y publicación coordinada con móvil tras campaña final. Sin pruebas/build/CI/publicación o entrega externa nuevas. Plan central documentos/GYM-VIP-V7/PLAN_AVISOS_HORARIOS_MOVIL.md; sin proveedores/recursos/cobros reales nuevos.


### Push de horarios V85 · local NO VALIDADO

Canal lógico PUSH_SCHEDULE en outbox existente: SchedulePushQueue/journal/clases encolan dentro de la transacción, worker especializado valida aviso actual/no leído/no archivado/24h, ámbito y sesión/dispositivo antes de FCM data-only. Claim/lease, claves padre/hijo, fanout10, UNKNOWN sin reenvío y cuotas explícitas hasta3; ACCEPTED no prueba entrega. Hijos usan familia:ID del registro, sin token FCM largo en recipient. Personal Android registra/desregistra binding propio por API específica; no derechos de socio o plataforma. API de elegibilidad no-store reutiliza detalle vigente; SUPER/SOPORTE excluidos de horario ordinario. Métricas condicionales de pendientes/incertidumbre. V85/SQL/pruebas/build/CI/publicación/FCM real NO EJECUTADOS, al cierre. Sin proveedor/variables/dependencias/infraestructura/cobros reales nuevos. Plan central documentos/GYM-VIP-V7/PLAN_PUSH_HORARIOS_MOVIL.md.


### Cierre del recorrido push · código local NO VALIDADO

GET /api/v1/member-app/inbox/{id}/schedule/notice devuelve un aviso de horario propio autorizado, con leído/archivo, fuera del límite100 de vista previa y sin marcarlo leído. Archivo de REPROGRAMADA propio ya leído usa proyección exacta cuando sale de recientes; no amplía otras fuentes. Query por UUID tipado, sin nueva tabla/índice/migración. Worker especializado aísla RuntimeException por claim, mantiene UNKNOWN local sin reenvío y conserva referencia de proveedor previamente registrada; resto del lote continúa y una caída posterior a send nunca implica repetir envío. Pruebas/SQL/build/CI/publicación/FCM real NO EJECUTADOS; V84/V85 pendientes. Plan central documentos/GYM-VIP-V7/PLAN_PUSH_HORARIOS_MOVIL.md. Sin proveedor/recursos/cobros reales nuevos.


## Estado V7 · 08/12/2026

API Spring Boot3.5.16/Java21, multiempresa/RBAC, PostgreSQL/Flyway, horarios/outbox. Compilación384 fuentes y36 pruebas acotadas aprobadas en este corte; SchedulePushClaimIntegrationTest preparado, SQL real pendiente. V68–V85 locales no se declaran aplicadas o publicadas. UNKNOWN no reenvía ni acredita cobro/entrega.

Trabajo en `Desarrollo-de-gym-multiempresa`; aceptación/publicación por incrementos y CI del SHA exacto. Sin cobros reales ni nuevos recursos cloud; piloto con límiteUS$25/mes. Véanse los documentos centralizados `../documentos/GYMVIP_V7_ESTADO_INICIAL.md` y `../documentos/GYM-VIP-V7/PLAN_VALIDACION_CIERRE_V7.md` para evidencias y pendientes. No se modificó main o develop en este corte.


## V7 · validación local y publicación por PR

La campaña completa del backend terminó el 08/12/2026 a las 17:05:36 (Lima): 1.235 pruebas, 0 fallos, 0 errores, 1 omisión de enlace simbólico Windows. PostgreSQL 18.7 temporal solo en loopback, esquema sintético recreado, Flyway hasta V85; apagado confirmado. No valida despliegue, pagos reales, emisión fiscal ni entrega FCM.

Corregidos el conflicto entre cancelación Orders y retención de revisión, el contrato DTO de candidatos, permisos de escrituras operativas y fixtures de integración (actores explícitos, caja sandbox, turnos compatibles, preservación de recibos inmutables). UNKNOWN nunca se convierte en pago. Las revisiones independientes cubren áreas específicas; no equivalen a auditoría exhaustiva de todas las funciones acumuladas.

Web: 356 casos, 355 aprobados y 1 omisión Windows, lint/build/arquitectura y 18 escenarios de permisos 390/1440 aprobados. Móvil: 255 pruebas en escritorio y en cada variante Android Debug/Release, sin fallos; no son 765 casos únicos. Comunicaciones: 13 pruebas simuladas aprobadas, sin envío real. La APK pública continúa siendo 1.1.18 build 20, anterior a estos cambios V7; no se publica una APK nueva en este corte.

Los cambios se preparan en Desarrollo-de-gym-multiempresa hacia develop mediante PR borrador. No se fusiona ni despliega este incremento sin CI del HEAD exacto y autorización correspondiente. Cobros reales desactivados, sin recursos/SKU/escala nuevos; límite US$25/mes conservado sin certificación nueva del gasto real. Fases V7 abiertas según la matriz de aceptación, no se asigna porcentaje inventado.


### Despliegue V7 verificado · 08/12/2026

Portal operativo en [Azure](https://gymvip-api-pilot.salmonwave-b60d55e2.westus.azurecontainerapps.io/login): backend fuente `97c8ae0`, portal fuente `a2fd663` (PR #35), revisión `gymvip-api-pilot--v4-97c8ae065886`. Se comprobaron disponibilidad PostgreSQL/servicio, login HTML, catálogo público y 14 comprobaciones CORS desde los orígenes Vercel; no equivalen a verificar todas las operaciones autenticadas ni entrega de proveedores.

Se conservan 0–1 réplicas, 0,5 CPU/1 GiB, servicios existentes y presupuesto mensual US$25. Culqi real sigue desactivado; Mercado Pago y POS siguen en sandbox. No se creó infraestructura ni una APK nueva.

Imagen desplegada por digest `sha256:eb8a0d4e4ff684170e16b65d0007df225b40ab72dff4769edb91b8f4daf1ac72`, con portal de CI verificado. El endpoint raíz conserva JSON para clientes que no solicitan HTML; un navegador recibe la interfaz. `/health/readiness` mantiene su contrato de disponibilidad y revisión.

Flyway confirmado en Azure: 19 migraciones aplicadas, desde V67 hasta V85, sin fallos en el arranque del 08/12/2026.


Actualizacion del portal tras PR #34: artefacto web e14058f de CI48195397841 y backend f41f744 de CI48191595906. /login confirma la revision web exacta; API/BD UP, catalogo3planes, CORS14/14 y login390/1440 comprobados sin credenciales ni mutaciones. El backend solo cambiaba README respecto de1ce23ba: no se agregaron migraciones en este rollout. Presupuesto mensual configurado25USD, escala0-1 y0.5CPU/1Gi conservadas; gasto mostrado1.3129343292USD no equivale a factura mensual final.


Actualizacion posterior a PR35/48: Azure sirve backend97c8ae0 y portal a2fd663, artefacto de CI48205239577. Revision gymvip-api-pilot--v4-97c8ae065886, readiness y cabecera frontend exactas comprobadas; catalogo3planes, login390/1440 y CORS14/14 aprobados con lectura anonima. Backend respecto de f41f744 solo cambiaba README, sin nuevas migraciones. Los nuevos tests de comandos CRM son aceptacion del cliente con HTTP simulado y no acreditan transacciones SQL/entrega externa.

### V7: aceptación de campañas con PostgreSQL

`CrmCampaignIntegrationTest` comprueba consentimiento IN_APP separado de fidelización, revocación y nueva aceptación, publicación/cancelación, idempotencia, revisiones, permisos y audiencia de 0/250/251 socios. Los comandos pasan por MockMvc y seguridad de métodos; el feed se consulta al servicio. No sustituye una prueba de login/JWT real ni verifica envíos externos o concurrencia.

El guard `IsolatedPostgresTestConfiguration` permite únicamente PostgreSQL de loopback y el esquema de QA. Los datos son sintéticos y tienen ámbito único por caso. Se conservan commits entre llamadas HTTP para comprobar el journal y el rollback real; el contenedor desechable de CI elimina la base al terminar. No ejecutar contra Azure, Render ni otra base existente.

La primera ejecución de CI sobre PostgreSQL encontró un fallo entre 1248 casos: el filtro HTTP general excluía al auditor de las consultas que el servicio sí permite. La corrección limita la entrada a GET de listado, audiencia y detalle; conserva los permisos de lectura, el ámbito de empresa/sede y el rechazo de escrituras. Se amplían esas regresiones sin cambiar su expectativa. La compilación y el nuevo CI se registran en el PR antes de integrar. No hay cluster local preparado, recursos, credenciales o cobros reales nuevos; límite de US$25/mes.

### V7: concurrencia y caducidad de campañas

La aceptación añade cinco carreras controladas: publicar con el mismo intento o con intentos distintos, y publicar mientras cambia el consentimiento, la sede o la inscripción de fidelización. Cada caso observa sesiones propias bloqueadas en PostgreSQL antes de liberar la transacción; no deduce concurrencia por una pausa fija. Los ejecutores se cierran en `finally` y las consultas tienen límites de espera. Los cambios de sede/fidelización son fixtures: no acreditan sus APIs completas.

Otros cinco casos usan un reloj fijo exclusivo de la prueba para comprobar el final del día en Lima y los límites de caducidad de ayer, hoy, 90 y 91 días. No se cambia el reloj compartido de Spring ni se modifica el historial al caducar.

Compilación local offline aprobada. Ejecución PostgreSQL de los diez casos nuevos pendiente en CI; no se usa una base de Azure/Render ni se inicia PostgreSQL local. Los resultados y el HEAD exacto se conservan en el PR #50 antes de integrar. Sin cambios de producción, dependencias, infraestructura o cobros reales.

### V7: modalidades y sede efectiva

La gestión de modalidades valida también la sede efectiva del socio cuando el contexto elegido tiene alcance de empresa y no incluye una sede. Una sede inactiva no habilita búsquedas de beneficiarios ni cambios de acreditación por omitir `branchId`. Se reutiliza `TenantScopeResolver`, sin ampliar roles ni deducir un contexto para SUPER_ADMIN.

Regresión reproducida antes de corregir y aprobada después. Validación local: 52 pruebas, cero fallos, errores u omisiones, con PostgreSQL 18.7 temporal y sintético en loopback, aislado de Azure/Render y detenido al terminar. Incluye 13 casos nuevos de familia, acreditación estudiantil y sesiones: contrato pagado, identidad separada, límite histórico, baja/reactivación, revisiones, ámbitos, revocación, último saldo y ledger conservado. Las llamadas directas a cobertura no certifican HTTP/QR ni concurrencia; no equivalen a aprobar todas las modalidades avanzadas de V7. La migración inicial V1–V85 pasó sobre la base nueva, sin acreditar actualización de datos históricos.

Pruebas en dispositivos reales reservadas para el cierre final. CI completo y revisión del HEAD se registran en el PR antes de integrar; no se cambia Azure, se promueve una APK o se activan cobros reales con este incremento. Presupuesto autorizado: US$25/mes.


### V7: concurrencia de modalidades y aliases

Tres carreras locales aprobadas en PostgreSQL real: dos beneficiarios por la última plaza familiar, dos asistencias por la última sesión y reintento simultáneo de un mismo registro. Antes de liberar el bloqueo, cada caso observa dos sesiones independientes esperando en PostgreSQL. Se comprueba un solo beneficiario/consumo/ledger, rollback de la asistencia rechazada y limpieza de fixtures/ejecutores. Estas pruebas directas de servicios no certifican el acceso HTTP/QR ni latencia productiva.

Los alias históricos ADMIN y GERENTE conservan el contrato familiar en sede activa y reciben el rechazo correcto en sede inactiva. Se repitieron las 20 pruebas seleccionadas de modalidades/contrato después de compilar ese refuerzo: cero fallos, errores u omisiones. Las tres carreras pasaron en una campaña separada de 19 casos, previa al cambio exclusivo de alias; el CI del nuevo HEAD ejecutará todo antes de integrar. Sin código productivo adicional, nuevos roles o dependencias, cambios Azure/Render, cobros reales o nueva APK. Dispositivos reales al cierre final; fase 2 conserva los demás pendientes.

## V7 · convenio corporativo en revisión
La modalidad CORPORATE separa pagador financiero y cobertura individual nominada. Un contrato por membresía, nómina/consentimiento por período y límite1–200; cuota histórica, revisión optimista y auditoría. V86 conserva modalidades anteriores. No duplica cobros ni concede acceso al pagador por defecto; solo misma empresa/sede original. API de personal con permisos existentes, proyección propia sin nóminas ajenas. Validación RUC local no acredita SUNAT. QR rechaza caducidad exacta y sedes inactivas. Implementación en Desarrollo-de-gym-multiempresa para PR a develop; no desplegada. APK21 aún anterior a CORPORATE. QA automatizada y revisión se registran en documentos/GYM-VIP-V7/PLAN_FASE_2_CORPORATIVOS_HTTP_QR.md del espacio común; hardware al cierre final. Sin pagos reales ni recursos cloud nuevos, presupuesto25USD/mes.

## Publicación corporativa verificada · 09/12/2026
PR51 integrado mediante GitHub en develop (merge6dc37c5; fuente aprobada37a3bad con1307pruebas y JAR correctos). La API y el portal están publicados en la Container App existente: https://gymvip-api-pilot.salmonwave-b60d55e2.westus.azurecontainerapps.io/login . Revisión v4-37a3bad087bc, frontend65d13fd y digest inmutablecd62d28f... verificados. V86 confirmada en logs de arranque; readiness/API/base UP, rutas protegidas401 y CORS exacto comprobados. No cambia permisos, red, secretos, escala o SKU. Nueve recursos y presupuesto25USD/mes, sin activar cobros reales. Pruebas físicas y entregas externas conservan puertas propias; no quedan acreditadas por salud o CI. Evidencias completas en documentos/GYM-VIP-V7/PUBLICACION_CORPORATIVOS_APK22.md del espacio de trabajo.

## V7 · aceptación autenticada por ámbito

PR52 de documentación integrado con CI aprobado. La [aceptación autenticada](docs/authenticated-acceptance.md) añade HTTP loopback real, login BCrypt, MFA y JWT persistidos a la matriz de modalidades. Cubre los 21 códigos de rol existentes, alias históricos, empresas/sedes ajenas y cambios de permisos o ámbito leídos desde PostgreSQL. El circuito corporativo comprueba pago central único, nominación, cobertura QR y revocación sin borrar historial.

Son pruebas de backend con fixtures sintéticos, sin nuevos permisos, endpoints, migraciones o cambios de producción. Modificar rol/empresa/sede por JDBC verifica la relectura del ámbito; no acredita el flujo administrativo de modificación ni su revocación de sesiones. La política completa de empresa inactiva, otros módulos, la aceptación autenticada Azure y los dispositivos físicos conservan verificaciones propias. No requiere una imagen o APK nueva ni activa pagos reales; los resultados finales se registran en el PR del mismo HEAD.

## V7 · aceptación administrativa REST y pantallas

PR53 integrado con CI del mismo HEAD aprobado. La [aceptación administrativa](docs/administrative-acceptance.md) amplía la matriz con comandos REST reales y comprueba la revocación de sesiones por rol, correo, estado y orden explícita, auditoría autorizada, delegación/alias y verificación privilegiada de contraseña/TOTP. El fixture común conserva la matriz anterior y registra correos sintéticos antes del alta para limpiar incluso si no se recibe el ID.

El navegador opt-in `AuthenticatedScreensAcceptance` ejecuta formularios reales de login/MFA y personal a390/1440px contra PostgreSQL/API locales. Requiere el frontend oficial y sus dependencias; **no se ejecuta por defecto en CI** ni se acredita por los mocks de interfaz. Resultados locales y CI se registran por separado. No implementa traslado de empleados ni declara aprobados Azure autenticado, hardware o proveedores externos. Sin código productivo, permisos, migraciones, APK o recursos cloud nuevos.
