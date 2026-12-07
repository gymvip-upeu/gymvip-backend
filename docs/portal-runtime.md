# Adaptador opcional del portal

La API publicada permanece independiente de este incremento. `gymvip.portal.enabled` está desactivado por defecto: no necesita archivos ni cambia rutas de la API existente. El portal desplegado continúa en Vercel.

El perfil opt-in `azure-pilot-portal` incorpora el artefacto verificado a `/app/portal` y habilita el adaptador en esa imagen. El perfil habitual de API y Comunicaciones conserva su comportamiento. No se recibe un dist local ni se copia a src/main.

`Build-ExistingPilotImage.py --service core --source-sha BACKEND_SHA --portal-source-sha FRONTEND_SHA` valida las fuentes completas incluidas en develop, sus CI exactos y un artefacto frontend único no expirado. El modo predeterminado solo consulta procedencia; `--publish` y la autorización del operador son necesarios para descargar, comprobar y publicar la imagen en el ACR existente. Las credenciales quedan en memoria del proceso hijo, nunca en parámetros o archivos del paquete.

La descarga usa el digest ZIP de GitHub y límites de tiempo/tamaño. Se rechazan duplicados, enlaces, rutas peligrosas, archivos extra, cabeceras arbitrarias y diferencias de hashes o tamaños. Solo los bytes verificados pasan al staging temporal bajo target, fuera del directorio que limpia Maven; se retira al terminar incluso cuando falla. Las etiquetas de imagen registran ambos commits y el digest del artefacto. La imagen queda fijada por digest y su etiqueta SHA no se sobrescribe. Este operador no despliega ni crea servicios.

`PortalBundle` vuelve a exigir esquema 1, SHA fuente completo, `sourceTreeClean=true`, API relativa y hashes/tamaños reales de todos los archivos al arrancar. Rechaza archivos privados o extra, mapas, enlaces, rutas reservadas, cabeceras arbitrarias, inventario incompleto y tamaños excesivos. La validación de bytes no sustituye la procedencia de CI que comprueba el operador.

`PortalRoutingFilter` entrega únicamente GET/HEAD de páginas conocidas y archivos inventariados. La raíz devuelve HTML cuando Accept lo solicita; conserva JSON para los consumidores de salud. API, health, actuator, el alias protegido `/system/status` y el tratamiento de errores quedan fuera de las páginas. Los archivos ausentes responden 404 sin HTML; las mutaciones continúan por los filtros y permisos REST existentes. No se modifica `SecurityConfig`.

La respuesta HTML conserva CSP, no-store, nosniff y DENY; los assets con huella usan caché inmutable. `X-Frontend-Revision` permite comprobar la procedencia publicada. No hay reescritura ilimitada de rutas ni exposición de archivos del servidor.

El servidor conserva `forward-headers-strategy: none`. La publicación compartida usa `Update-AzurePilotImage.ps1 -AllowPublicApi -AllowPortalOrigin` para agregar únicamente el origen HTTPS **exacto** de la API piloto al CORS administrativo, conservando el origen Vercel existente y la allowlist pública de la landing. La misma actualización aplica imagen/SHA/CORS sin tocar red, secretos, identidad, escala ni otros datos de la plantilla. El flag del portal solo sirve para ese host y exige API pública autorizada; rechaza otros hosts, orígenes extra y comodines. Los tests comprueban además el preflight Spring y rechazan un dominio ajeno parecido. No se habilita confianza general en cabeceras reenviadas.

Contratos locales: `PortalBundleTest`, `PortalRoutingFilterTest`, `PortalActivationTest` y `HealthControllerUnitTest`. `PortalSecurityIntegrationTest` comprobó las cadenas reales de Spring en CI con PostgreSQL aislado (1.194 pruebas aprobadas en el corte del adaptador). Las fixtures son manuscritas y el layout dist se crea únicamente en directorios temporales de pruebas, no se versiona una compilación del frontend. `python -m unittest discover -s infra/azure -p 'test_*.py'` verifica offline el empaquetador y las políticas existentes, sin llamadas cloud.

Se sigue aplicando el digest únicamente sobre la aplicación existente, conservando recursos, escala 0–1, secretos, firewall y flags sandbox. Al compartir host, frontend y API comparten también el arranque en frío. La comprobación de portal exige navegador y permisos REST; readiness UP por sí solo no acredita una página publicada ni entrega de proveedores. La URL y los SHA comprobados se registran en la documentación canónica después de publicar.

Referencia del perfil: [Jib: archivos adicionales de imagen](https://github.com/GoogleContainerTools/jib/blob/v3.5.2-maven/jib-maven-plugin/README.md#adding-arbitrary-files-to-the-image).
