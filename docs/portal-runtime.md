# Adaptador opcional del portal

La API publicada permanece independiente de este incremento. `gymvip.portal.enabled` está desactivado por defecto: no necesita archivos ni cambia rutas de la API existente. El portal desplegado continúa en Vercel.

Cuando se complete la incorporación verificable del artefacto frontend a la imagen, `GYMVIP_PORTAL_ENABLED=true` habilitará el adaptador y `GYMVIP_PORTAL_ROOT` identificará el paquete de solo lectura (por defecto `/app/portal`). Este incremento todavía no añade el perfil Jib ni la obtención de artefactos GitHub; no se debe habilitar sin esas verificaciones.

`PortalBundle` exige esquema 1, SHA fuente completo, `sourceTreeClean=true`, API relativa y hashes/tamaños reales de todos los archivos. Rechaza archivos privados o extra, mapas, enlaces, rutas reservadas, cabeceras arbitrarias, inventario incompleto y tamaños excesivos. La validación de bytes no sustituye comprobar procedencia de CI: el operador deberá verificar que el SHA frontend esté integrado en develop, CI aprobado, artefacto y digest exactos, extracción acotada y ambos commits registrados en la imagen.

`PortalRoutingFilter` entrega únicamente GET/HEAD de páginas conocidas y archivos inventariados. La raíz devuelve HTML cuando Accept lo solicita; conserva JSON para los consumidores de salud. API, health, actuator, el alias protegido `/system/status` y el tratamiento de errores quedan fuera de las páginas. Los archivos ausentes responden 404 sin HTML; las mutaciones continúan por los filtros y permisos REST existentes. No se modifica `SecurityConfig`.

La respuesta HTML conserva CSP, no-store, nosniff y DENY; los assets con huella usan caché inmutable. `X-Frontend-Revision` permite comprobar la procedencia publicada. No hay reescritura ilimitada de rutas ni exposición de archivos del servidor.

El servidor actual usa `forward-headers-strategy: none`. La futura publicación compartida deberá incluir su origen HTTPS Azure **exacto** en la configuración CORS, conservando los orígenes Vercel autorizados; los tests comprueban el preflight y rechazan un dominio ajeno parecido. Este cambio de entorno todavía no se aplica. No se habilita confianza general en cabeceras reenviadas ni comodines CORS.

Contratos locales: `PortalBundleTest`, `PortalRoutingFilterTest`, `PortalActivationTest` y `HealthControllerUnitTest`. `PortalSecurityIntegrationTest` comprueba las cadenas reales de Spring en CI con PostgreSQL aislado; compilarlo no acredita su ejecución. Las fixtures son manuscritas y el layout dist se crea únicamente en directorios temporales de pruebas, no se versiona una compilación del frontend.
