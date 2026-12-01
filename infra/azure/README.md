# Despliegue GYM VIP en Azure

## Estado vigente — 01/12/2026

Este apartado sustituye los estados históricos de preparación que siguen debajo.
Se actualizaron las dos aplicaciones existentes, sin crear recursos ni modificar Render.
El grupo conserva nueve recursos; ambas apps mantienen mínimo 0 / máximo 1 réplica.

- API: revisión `gymvip-api-pilot--v4-43ceaf76912f`, fuente develop `43ceaf76912fc4fb9c31d26c58b169dda393dd9f`. Readiness y liveness HTTP 200; Flyway V56 confirmado en logs de arranque.
- Comunicaciones: revisión `gymvip-comms-pilot--v4-c93037ed106f`, fuente develop `c93037ed106f2588bbf286d9b60e846160613a1e`. ARM indica revisión lista; ingreso interno. La entrega real de proveedores no se acredita con este estado.
- API pública HTTPS autorizada expresamente por el propietario después de una denegación automática inicial. Se quitaron restricciones IP **solo** de `gymvip-api-pilot`. JWT, MFA, permisos y los dos orígenes CORS exactos permanecen. No se abrió PostgreSQL ni el microservicio a Internet.
- URL pública: `https://gymvip-api-pilot.salmonwave-b60d55e2.westus.azurecontainerapps.io`. El sufijo es `.io`, nunca `.SSio`.
- Cuenta inicial `superadmin@gymvip.pe`: contraseña en Key Vault `kv-gymvip-061cddc`, secreto `pilot-bootstrap-password`. No se muestra ni se copia a documentos. El login exige configurar MFA antes de permitir diagnóstico y administración; el 403 previo a ese paso es esperado.
- `Verify-AzurePilotDatabase.java` espera core V56 y comunicaciones V4. La conexión SQL directa desde esta laptop agotó el tiempo: no se amplió el firewall para eludirlo ni se acredita esa comprobación SQL como aprobada.
- Jib construye sobre el mismo ACR por digest. ACR Tasks no está permitido por esta suscripción. No repetir aprovisionamiento para reconstruir metadatos ni usar las plantillas completas de gateway/VM como receta del piloto económico.

La documentación central en `documentos/GYM-VIP-V4/INTEGRACIONES-IMPORTACION/` distingue despliegue, autenticación y entrega. Budget US$25 sigue siendo una alerta, no un corte automático de facturación. Datos Render y Azure siguen separados.

## Piloto económico autorizado — 30/11/2026

La autorización posterior permite desplegar **solo el piloto aislado**, guardar secretos en Key Vault y crear roles en sus bases nuevas, con presupuesto solicitado US$25/mes y sin tocar Render. Las secciones antiguas «sin despliegue» conservan la preparación histórica; no describen esta autorización posterior. La arquitectura completa con gateway, VM de métricas y bases privadas **no se despliega dentro de este piloto**.

- Reutilizar `rg-gymvip/env-gymvip`; no crear clones de entorno ni repetir recursos tras reiniciar la laptop. Consultar estado y operaciones primero.
- Fundación: ACR Basic, Key Vault RBAC, PostgreSQL 18 B1ms/32 GB en North Central US y dos bases `gymvip_pilot_core` / `gymvip_pilot_comms`. Roles distintos con permisos solo en su base. No importar datos ni credenciales de Render.
- El entorno existente era **Express**, aunque una API antigua mostraba un perfil Consumption. Express rechaza referencias Key Vault. Consultar `environmentMode` con API `2026-07-01`; el runtime exige `WorkloadProfiles` y estado `Succeeded`. La conversión del mismo entorno puede permanecer `Updating`: no repetir despliegue durante ella. Solo perfil Consumption, sin cómputo dedicado.
- Identidad de build: solo AcrPush; identidades de servicio: AcrPull y lectura de secretos concretos. La identidad de build no lee Key Vault. La federación usa subject OIDC efectivo con IDs inmutables y rama de trabajo; nunca exportar una contraseña ACR a GitHub.
- Aplicaciones `gymvip-api-pilot` y `gymvip-comms-pilot`, 0–1 réplicas, imágenes fijadas por digest; API restringida a IP del operador, comunicaciones internas, sin mensajes reales ni pagos live. El acceso de PostgreSQL se habilita por IP exacta de egreso de las aplicaciones, nunca con regla abierta a todo Azure.
- Las plantillas de runtime no publican los sitios estáticos ni cambian destinos de Vercel/Render. La base nueva no está preparada para sustituir producción. Escala cero no garantiza ejecución continua del scheduler.

Scripts del piloto: `Initialize-AzurePilot.ps1` recupera secretos existentes antes de generar otros y `-ProvisionDatabase` se limita al host/roles piloto. `Deploy-AzurePilotRuntime.ps1 -PreviewOnly` compila y comprueba what-if; sin ese switch despliega las mismas aplicaciones y **nunca modifica firewall**. El egreso se administra exclusivamente mediante `Set-AzurePilotEgress.ps1 -AllowSharedPool`, con autorización específica. Los metadatos de fases se guardan en `target/azure-pilot-*-result.json`, excluidos de Git; no contienen credenciales. Si faltan, recuperarlos de los despliegues existentes antes de ejecutar, en lugar de aprovisionar otra fundación.

**Coste y apagado:** Budget US$25 con alertas 80%, 100% y previsión; no es un tope de factura. El cálculo fijo publicado debe contrastarse con la región real y 744 horas si se presupuestan 31 días. No incluye consumo variable de CPU/memoria, transferencia, operaciones de secretos, impuestos ni otros recursos de la suscripción. Revisar Cost Management por recurso y previsión durante el piloto; si se acerca al límite, detener las apps y el PostgreSQL piloto. PostgreSQL detenido conserva coste de almacenamiento y puede reiniciarse automáticamente según límites del servicio: revisar esa fecha. No eliminar grupo/base para apagar consumo sin exportar y acordar conservación. ACR y almacenamiento siguen facturándose aunque las apps estén a cero.

**Estado:** los resultados verificables y el bloqueo de cada paso se mantienen en la documentación central de la misión 3.0. Compilar Bicep, crear Key Vault o recibir ARM Succeeded no demuestra readiness, Flyway o entrega. Las capacidades Express se contrastan con [Microsoft](https://learn.microsoft.com/azure/container-apps/express-overview); el subject OIDC, con [GitHub](https://docs.github.com/en/actions/reference/security/oidc).

**Bloqueo de red constatado:** la conversión del mismo entorno terminó correctamente y ARM aplicó ambas apps. Sin embargo, la revisión core se reinició porque PostgreSQL agotó la conexión antes de Flyway; readiness no aprobó. Azure declara un pool SNAT compartido de 160 IP, no una salida dedicada. La revisión automática rechazó habilitar el pool completo por ampliar el acceso a otras aplicaciones que comparten esas direcciones. Esa acción NO se ejecutó. Se detuvieron ambas apps para evitar consumo continuo; bases y secretos se conservan. La consulta de IP observada mediante exec también falló en el contenedor que se reiniciaba. No afirmar que el piloto está funcionando por ARM Succeeded ni por latestReadyRevisionName.

`Set-AzurePilotEgress.ps1` es una propuesta bloqueada por defecto: sin `-AllowSharedPool` rechaza antes de consultar Azure. Ese switch requiere autorización específica posterior, no se deduce de la autorización de guardar secretos. Si se aprueba, limita la actuación al servidor piloto y a IP /32 declaradas por las dos apps (máximo 256, sin 0.0.0.0); sigue siendo un pool compartido y necesita TLS y credenciales distintas. La alternativa es una red privada/salida dedicada con estimación revisada, sin superar presupuesto por iniciativa propia. No iniciar nuevamente las apps hasta resolver esa decisión. La suite de guardas ahora incluye cuatro casos, todos sin conexiones ni secretos.

**Autorización posterior del mismo día:** el propietario autorizó expresamente el pool compartido solo para el piloto sintético. La unión observada de las dos aplicaciones contiene161 IP, fijadas en `pilot-egress.approved.json`; cualquier cambio del conjunto vivo se rechaza y exige revisión. Antes y después se rechazan rangos, 0.0.0.0 y direcciones extra no aprobadas, conservando la excepción exacta del operador. Las reglas no se eliminan automáticamente. PostgreSQL debe estar Ready; una aceptación HTTP202 se sigue hasta Succeeded y se contrasta con el listado real, porque la primera tanda falló asíncronamente por InactiveServerState mientras la base estaba detenida.

`Test-AzurePilot.Tests.ps1` ejecuta10 casos locales sin conexión. `Verify-AzurePilot.ps1` es una comprobación operativa separada: lee las credenciales propias del piloto desde Key Vault en memoria, verifica TLS, ausencia de privilegios elevados y CONNECT entre las dos bases, y exige Flyway54 core/3 comunicaciones. No consulta filas de clientes ni modifica roles/datos; rechaza hosts de Render antes de conectar. La imagen core se fija a9ab6a97, con599 pruebas aprobadas, e incluye el PR #25 de compatibilidad y ámbito; no confundir el SHA de la imagen con commits posteriores que solo cambian infraestructura.

## Arquitectura completa futura (fuera del presupuesto piloto)

La infraestructura se aplica por ambiente. El workflow manual en `develop` ejecuta un what-if por defecto. GitHub debe tener ambientes protegidos `staging` y `production`, federación OIDC por ambiente y revisión obligatoria de producción.

## Prerrequisitos del ambiente

- Grupo de recursos y región con cuota. El entorno existente `env-gymvip` carece de VNet. La plantilla `network.bicep` crea las subredes privadas separadas, sus enlaces DNS y un entorno Container Apps interno. El workflow valida que se le indique un entorno interno.
- Azure Container Registry y una identidad administrada con permiso de lectura de imágenes y secretos. Las imágenes de los dos servicios Java se construyen desde los commits aprobados y se referencian mediante digest.
- Key Vault con secretos diferentes por ambiente. `coreSecretUrls` y `commsSecretUrls` reciben objetos con nombres de variables y URI de secretos. Los valores de los secretos se inyectan en ejecución y se excluyen del repositorio y de los parámetros del workflow.
- Las entradas públicas llegan por un gateway HTTPS que expone solo rutas de negocio de la API y el webhook de comunicaciones. Restringir `/actuator/**` a la red interna y comprobarlo desde fuera. Configurar CORS con los orígenes exactos del portal y la landing.

## Secuencia de staging

1. Revisar costos y rangos de red con el operador. Compilar `network.bicep`, `database.bicep`, `monitoring.bicep` y `main.bicep`. Ejecutar `az deployment group what-if` sobre cada plantilla con los parámetros del ambiente. Usar los IDs de salida de la red como entrada de las otras plantillas y configurar el ingreso público mediante un gateway.
2. Aprovisionar PostgreSQL privado. Crear un rol propietario y una credencial distinta por cada base. Core usa `gymvip_core` y comunicaciones `gymvip_comms`. Dar a cada servicio acceso solo a su base. Revocar accesos públicos de conexión, habilitar TLS y guardar las credenciales en Key Vault.
3. Desplegar ambos servicios en modo de prueba. Para el backend configurar JWT, la URL JDBC, el usuario y el secreto de conexión, token de comunicaciones y token del scrape. Para comunicaciones configurar JDBC y token de servicio, y otro token de scrape. Validar readiness y Flyway. Mantener Culqi live desactivado y comunicaciones en simulación durante este paso.
4. Publicar los builds estáticos desde `develop` en los dos recursos Static Web Apps. El portal necesita `VITE_API_BASE_URL` y la URL HTTPS de Grafana si está accesible por operadores. La landing necesita `PUBLIC_API_BASE_URL`, `PUBLIC_SITE_URL` y `PUBLIC_ADMIN_URL`. Configurar fallback a `/index.html` exclusivamente en el portal SPA.
5. En la VM privada, montar el disco de datos para Docker y copiar los archivos de `infra/monitoring`. Crear `prometheus.yml` desde el ejemplo con los FQDN internos. Cargar en `/etc/gymvip/metrics/` el token de cada servicio y la contraseña inicial de Grafana desde el almacén de secretos, con permisos de lectura para sus procesos. Usar imágenes de Prometheus y Grafana aprobadas por digest y ejecutar `docker compose config --quiet` seguido de `docker compose up -d`. Grafana escucha en loopback para acceso por túnel privado. Para habilitar el enlace web, configurar un proxy HTTPS de operadores con autenticación.
6. Probar una solicitud de alta empresarial, reportes por empresa y sede, cobro de prueba y webhook repetido, QR, entrega de WhatsApp y Resend y Android físico con FCM. Para pagos o comunicaciones reales, habilitar canales en el ambiente solo después de demostrar el recorrido de prueba con las credenciales autorizadas. Comprobar un scrape correcto y rechazo sin token, una alarma por fallo controlado y una restauración en otra base privada.

## Producción y reversión

Registrar la revisión activa de cada Container App, artefactos de ambos sitios, versión APK y evidencia de restauración antes del corte. En caso de fallo revertir tráfico y artefactos a las versiones aprobadas. Tratar una migración ya aplicada como cambio de datos y ensayar cualquier restauración en una copia antes de modificar producción. Documentar el punto de recuperación y la ventana estimada con el volumen real.

La preparación local no aprovisiona recursos ni acredita la configuración de red, el presupuesto o la entrega de proveedores.

## Preparación validada el 30/11/2026 — sin despliegue

Autorización vigente: preparar únicamente. No ejecutar `azure-runtime.yml`, `az deployment group create`, aprovisionamiento de red/base/VM/gateway, publicación de imágenes ni cambio de DNS. Tampoco activar cobros reales. La compilación Bicep y el script siguiente trabajan solo con archivos locales y no acreditan presupuesto, recursos ni permisos existentes.

```powershell
# 1 caso sintético válido y 6 casos rechazados; no requiere sesión Azure.
./infra/azure/Test-AzureReadiness.Tests.ps1
# Añade compilación local de cuatro plantillas; requiere Azure CLI + Bicep instalados.
./infra/azure/Test-AzureReadiness.Tests.ps1 -Compile
# Validar un archivo ARM propio, sin secretos literales.
./infra/azure/Test-AzureReadiness.ps1 -ParametersPath <archivo-local.parameters.json> -Compile
```

El preflight exige imágenes del registro elegido por digest `@sha256:...`, referencias HTTPS de Key Vault, token interno común, orígenes HTTPS exactos y configuración coherente de canales. No consulta ni crea recursos. El ejemplo de las pruebas usa recursos ficticios y no sirve para desplegar. Los archivos generados quedan en `target/`, excluido de Git.

`main.bicep` permite `commsMode`, `emailMode`, `emailProvider`, `emailFrom`, `staticSku`, `publicAllowedOrigins` y `minReplicas`. Defaults: canales en simulación y Culqi live desactivado. Staging usa Static Web Apps Free y cero réplicas mínimas; producción Standard y una réplica mínima para ambos servicios. Se añade una sonda de inicio con hasta cinco minutos para el arranque Java. La readiness sigue validando salud después de abrir el puerto. Cero réplicas detiene procesos programados/outbox en inactividad: no garantiza envíos hasta que se reactive el servicio. No se presenta esta arquitectura como gratuita: PostgreSQL, gateway, ACR, almacenamiento, VM de observabilidad, tráfico y réplicas pueden generar cargos aunque no haya usuarios.

### Parámetros y secretos previos al futuro despliegue

| Servicio | Configuración privada o de ejecución | Comprobación necesaria |
|---|---|---|
| Backend | Referencias `DB_JDBC_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JWT_SECRET`, `COMMS_SERVICE_TOKEN`; `APP_COMMS_URL` HTTPS interno | Readiness UP, revisión correcta, migraciones y aislamiento empresarial |
| Comunicaciones | Referencias `COMMS_DB_URL`, `COMMS_DB_USERNAME`, `COMMS_DB_PASSWORD`, mismo `COMMS_SERVICE_TOKEN` | Base separada y petición autenticada desde backend; rechazo sin token |
| Web | `VITE_API_BASE_URL` HTTPS público; opcional DSN público y enlaces de operadores | Ninguna clave privada en `VITE_*`; CORS exacto del portal |
| Público | `PUBLIC_API_BASE_URL`, `PUBLIC_SITE_URL`, `PUBLIC_ADMIN_URL` y metadatos APK aprobados | Directorio, solicitud B2B y descarga desde el dominio definitivo |
| Android | URL de API pública de la compilación y proyecto Firebase coincidente | Permisos, sesión y entrega en dispositivo físico |

Antes del corte faltan la verificación del entorno interno/VNet, rol AcrPull de la identidad, acceso de lectura a secretos, conectividad privada PostgreSQL, gateway público con TLS/DNS y protección de `/actuator/**`. El webhook público debe alcanzar su ruta específica. No exponer el servicio completo de comunicaciones ni su token interno. Preparar respaldo y restauración, presupuesto y alertas de gasto; migrar producción requiere una autorización posterior.

### Activación de APIs y mensajería, también aplicable al Render actual

Configurar variables privadas desde el panel del servicio o Key Vault, nunca en Git ni en la SPA. Reiniciar/desplegar el servicio que recibe el cambio y verificar la revisión antes de probar. Los estados «configurado», «salud UP» y «entregado/cobrado» son evidencias distintas.

1. **Puente de comunicaciones.** Backend: `APP_COMMS_URL` (o `COMMS_SERVICE_URL`) y `COMMS_SERVICE_TOKEN`. Comunicaciones: el mismo token y su propia base. Una URL de backend no sustituye a la URL del microservicio. Comprobar primero conectividad autenticada y outbox; luego cada proveedor. No desactivar autenticación para arreglar un 401.
2. **Correo Resend.** Verificar dominio propio y registros DNS requeridos en Resend; habilitar en comunicaciones `EMAIL_MODE=production`, `EMAIL_PROVIDER=resend`, `EMAIL_FROM` del dominio aprobado y `RESEND_API_KEY`. En Azure esos modos/remitente son parámetros y la clave es una referencia en `commsSecretUrls`. Probar con un destinatario propio autorizado la recuperación y el cambio de correo, confirmar recepción/código y que un fallo no sustituye el correo existente. Documentación: https://resend.com/docs/dashboard/domains/introduction.
3. **WhatsApp Meta.** Cuenta empresarial y número habilitados, `WHATSAPP_PROVIDER=meta`, `WHATSAPP_ENABLED=true`, `COMMS_MODE=production`, `WHATSAPP_PHONE_ID`, `WHATSAPP_ACCESS_TOKEN`, `WHATSAPP_APP_SECRET`, `WHATSAPP_WEBHOOK_VERIFY_TOKEN`; según configuración `WHATSAPP_WABA_ID`, `WHATSAPP_SIGNUP_TEMPLATE`, `WHATSAPP_SIGNUP_LANGUAGE`. Configurar callback HTTPS de comunicaciones y plantillas aprobadas para altas. Verificar el número autorizado de prueba y el estado de entrega; un HTTP aceptado no prueba recepción. No cambiar `WHATSAPP_API_VERSION` sin probar compatibilidad de la versión soportada. Guía oficial: https://developers.facebook.com/documentation/business-messaging/whatsapp/get-started.
4. **Alta de clientes.** Solo activar `MEMBER_SIGNUP_ENABLED=true` en backend después de comprobar los canales requeridos para códigos. Contrastar `GET /api/v1/public/member-signups/availability`, luego un alta de prueba con correo/teléfono propios autorizados. La app distingue disponibilidad desconocida de registro deshabilitado; activar la bandera sin entrega funcional no completa el registro.
5. **FCM.** Backend: `FIREBASE_PROJECT_ID` y `FIREBASE_SERVICE_ACCOUNT_BASE64` privados; Android: configuración del mismo proyecto Firebase. Solicitar permiso de notificaciones en el sistema, registrar token del dispositivo y probar envío/recepción con sesión del rol adecuado. No enviar credenciales de Firebase al portal. Una campana de bandeja no prueba entrega push. Referencia: https://firebase.google.com/docs/cloud-messaging/android/get-started.
6. **ApiPeruDev.** `APIPERUDEV_TOKEN` en backend; el adaptador DNI lee `app.apiperudev.enabled` y `app.apiperudev.base-url`. El diagnóstico de configuración no consume consultas. Verificar con un documento permitido y cuota disponible; no asumir que el acceso a DNI habilita RUC. La afiliación empresarial requiere también el contrato/servicio RUC correspondiente y revisión de datos de la empresa; no aprobar solo por existir un número.
7. **Sentry.** Backend: `SENTRY_DSN` y `SENTRY_ENVIRONMENT`; web: únicamente DSN público en el ajuste admitido por el build. Los tokens de publicación de sourcemaps son secretos del CI, nunca `VITE_*`. Verificar un evento controlado sin datos privados. Mantener el diagnóstico técnico exclusivo de SUPER_ADMIN.

### Pasarela rápida: usar el CulqiLink existente y probar conciliación

No se introduce una segunda pasarela. En backend configurar **clave secreta de prueba** `CULQI_SECRET_KEY=sk_test_...` y conservar `CULQI_LIVE_ENABLED=false`. El cliente actual crea enlaces de un uso con importe PEN, consulta eventos y cargos directamente al proveedor y tiene límites de conexión/lectura. El formulario de pago queda en Culqi; ninguna clave secreta se incorpora a web o APK.

- Habilitar CulqiLink y los medios contratados en la cuenta del comercio. Configurar webhook HTTPS público `POST /api/v1/payments/culqi/webhook`. El cuerpo aporta un ID de evento; el servidor consulta `/events/{id}` y `/charges/{id}` con su clave, comprueba moneda/importe/correlación antes de registrar el cobro. No se acepta una captura, retorno de navegador o mensaje del cliente como confirmación de pago.
- **Contrato actual:** procesa `charge.creation.succeeded` y cargo `venta_exitosa`. No confundirlo con un flujo de órdenes `order.status.changed`. Si una billetera o producto contratado solo emite eventos de orden, falta adaptar y probar ese contrato antes de anunciar conciliación automática para ese medio. No afirmar que Yape/Plin están operativos solo por mostrarlos en una lista.
- Crear una membresía de prueba desde el flujo normal, abrir el enlace, completar un pago de sandbox, confirmar webhook/cargo, estado final y un único movimiento de cobro/comisión. Repetir el evento y confirmar idempotencia; comprobar importes erróneos, enlace vencido y cargo sin correlación, que deben quedar sin activar membresía automáticamente. Probar también devolución y su contrapartida, coste de pasarela, descuento, comisión y neto del gimnasio en conciliación.
- Habilitar `sk_live_...` y `CULQI_LIVE_ENABLED=true` únicamente tras validar el comercio y estas pruebas con autorización para cobros reales. Los enlaces que no se correlacionan permanecen pendientes/revisión; no forzar «pagado» para ocultar un fallo.

Referencias del proveedor: https://docs.culqi.com/es/documentacion/pagos-links/generar-un-link-de-pago/ y https://docs.culqi.com/es/documentacion/pagos-online/webhooks/. Los endpoints implementados deben contrastarse con el producto habilitado en la cuenta, especialmente para billeteras.

### Estado de esta entrega

APROBADO: compilación Bicep local, preflight válido y seis rechazos; correcciones preparadas para CI. NO EJECUTADO: despliegue Azure, comprobación de recursos reales, DNS/gateway, entrega a terceros, pago sandbox/real y FCM físico. Las credenciales y cuentas de proveedores deben habilitarlas sus propietarios; esta preparación no acredita que todos los servicios estén operativos.

## Comprobación operativa de integraciones (sin publicar secretos)

`./scripts/Test-GymVipIntegrations.ps1` lee los `.env` locales de backend y comunicaciones y devuelve solo estados, nombres de variables faltantes y la prueba necesaria. No imprime sus valores y no demuestra cómo está configurado Render. Las claves de Resend pueden ser de solo envío: un rechazo al listar dominios no basta para declarar que el correo está averiado. Meta OAuth 190 requiere revisar/renovar la credencial; `CONFIGURED_REAL` describe presencia de configuración, no autenticación ni entrega.

```powershell
# Diagnóstico exclusivamente local; sin mensajes, documentos ni cobros.
./scripts/Test-GymVipIntegrations.ps1
# Añade GET público de readiness. No revela la versión Flyway sin sesión autorizada.
./scripts/Test-GymVipIntegrations.ps1 -PublicChecks
# Solo si se desea comprobar la migración desde una sesión SUPER_ADMIN propia:
$sessionForCheck = Read-Host 'Token de tu sesión SUPER_ADMIN (no se mostrará)' -AsSecureString
./scripts/Test-GymVipIntegrations.ps1 -PublicChecks -SessionToken $sessionForCheck
$sessionForCheck = $null
# Alternativa habitual, sin token en consola: web > Configuración > Integraciones
# y Observabilidad > Actualizar diagnóstico. PostgreSQL debe indicar Flyway V53.
```

No copiar tokens ni `.env` al chat, repositorio o capturas. El token opcional solo vive durante la comprobación; no se escribe en disco. Los nueve escenarios sintéticos del script `.Tests.ps1` se ejecutan en CI, sin peticiones externas ni cargos. Las consultas documentarias y envíos reales son otra prueba; requieren datos/destinatarios autorizados y su propia evidencia.

### Pasos para cerrar los proveedores

| Prioridad | Servicio | Acción del propietario | Evidencia para cerrar |
|---|---|---|---|
| 1 | Comunicaciones | En Render, backend APP_COMMS_URL (o COMMS_SERVICE_URL) y el mismo COMMS_SERVICE_TOKEN privado en ambos servicios; guardar y desplegar/reiniciar el servicio afectado | Salud y GET de canales autenticado HTTP 200; después probar el flujo que origina el mensaje |
| 1 | Resend | Dominio remitente verificado; en comunicaciones EMAIL_MODE=production, EMAIL_PROVIDER=resend, EMAIL_FROM y RESEND_API_KEY de envío del dominio adecuado | Aceptación por Resend y recepción en una dirección propia autorizada; después cambio de correo/recuperación en web y app |
| 1 | Meta | WHATSAPP_ACCESS_TOKEN vigente del negocio y acceso al número/WABA, PHONE_ID correcto, APP_SECRET, WEBHOOK_VERIFY_TOKEN y plantilla requerida aprobada | Lectura autorizada del número y mensaje al destinatario permitido con callback de entrega. No basta con la bandera REAL |
| 1 | Culqi | Clave sk_test en CULQI_SECRET_KEY; CULQI_LIVE_ENABLED=false; configurar POST /api/v1/payments/culqi/webhook para eventos de cargo admitidos | Pago sandbox confirmado, repetición del evento sin duplicado, comisión/coste/descuento/neto y devolución correctos |
| 1 | FCM | FIREBASE_SERVICE_ACCOUNT_BASE64 y FIREBASE_PROJECT_ID privados en backend; proyecto Android coincidente | Dispositivo físico con permiso y recepción real por cuenta/rol. Project ID por sí solo no permite enviar |
| 2 | ApiPeruDev | APIPERUDEV_TOKEN vigente en backend y cuota disponible; ya existen adaptadores DNI y RUC | Consulta de un documento/RUC autorizado y resultado correcto. RUC no prueba por sí solo la representación de la empresa |
| 2 | Sentry | SENTRY_DSN del backend y DSN público del portal según configuración del build | Evento controlado visible, sin datos privados ni credenciales |

Para corregir el correo de una cuenta ya creada: usar Mi perfil > Cambiar correo, contraseña actual y código recibido en la dirección correcta. No editar directamente el registro ni saltar la verificación; el correo de destino de una prueba no modifica la cuenta.

Fuentes oficiales: [Resend: permisos de claves](https://resend.com/changelog/new-api-key-permissions), [Meta: errores OAuth](https://developers.facebook.com/docs/graph-api/guides/error-handling), [Firebase Android](https://firebase.google.com/docs/cloud-messaging/android/get-started), [ApiPeruDev RUC](https://docs.apiperu.dev/referencia/consultar-ruc/). Azure mantiene solo preparación, sin despliegue ni cargos.
