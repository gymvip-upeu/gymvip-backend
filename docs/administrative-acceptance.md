# Aceptación administrativa y navegador · V7

`AuthenticatedAdministrativeAcceptanceIntegrationTest` usa los mismos fixtures aislados y transporte HTTP real que la [matriz autenticada de modalidades](authenticated-acceptance.md). Las operaciones administrativas pasan por sus endpoints REST, sin sustituir el cambio de rol/estado/sesiones con SQL. Los datos iniciales siguen siendo sintéticos.

Los 11 casos comprueban delegación ordinaria con ADMIN_EMPRESA/ADMIN/GERENTE_GENERAL/GERENTE, revocación del JWT anterior, permisos posteriores y auditoría de la operación; rechazo de cambios y lecturas entre empresas/sedes; protección de rol propio y escalada; contraseña y TOTP vigentes en migración/revocación privilegiada; cambio de correo conservando contraseña; revocación explícita e inactivación/reactivación; alta con empresa/sede explícitas y correo duplicado.

La extracción de `AuthenticatedAcceptanceFixture` conserva los 33 casos anteriores. El esquema `gymvip_test_jorge` y el destino PostgreSQL loopback se verifican antes de Flyway. No usar credenciales, cuentas o bases de Azure/Render.

```powershell
.\mvnw.cmd test "-Dtest=AuthenticatedTenantAcceptanceIntegrationTest,AuthenticatedAdministrativeAcceptanceIntegrationTest"
```

## Navegador real, ejecución explícita

`AuthenticatedScreensAcceptance` es una prueba opt-in entre los repositorios oficiales backend y frontend. **No forma parte de la selección predeterminada de Surefire ni se acredita por el CI estándar del backend.** Falla si falta el repositorio frontend o su script; nunca se omite silenciosamente. Requiere Node, dependencias frontend y Playwright/Chromium (Edge en Windows), además del mismo PostgreSQL sintético.

```powershell
.\mvnw.cmd test "-Dtest=AuthenticatedScreensAcceptance"
```

La prueba arranca la API Spring en loopback con un puerto aleatorio y ejecuta `gymvip-frontend/scripts/qa-authenticated-administration.mjs`. Vite empaqueta la aplicación real con `configFile:false` y `envDir:false`; un servidor estático QA escucha exclusivamente `127.0.0.1:5179` y reenvía `/api/v1` solo a ese backend loopback. Un puerto ocupado hace fallar el arranque, sin detener procesos existentes. El hijo recibe solo variables del sistema y fixtures sintéticos, no `.env` privados. El runner bloquea solicitudes que no pertenezcan a los dos orígenes locales y comprueba además CORS con peticiones directas de navegador a la API.

Se inicia sesión por formulario con BCrypt y JWT reales; SUPER_ADMIN completa MFA. No se inyectan sesiones en storage, no se simulan respuestas de la API y no se conservan tokens en evidencias. El recorrido prueba personal de ADMIN_EMPRESA/GERENTE_SEDE, filtros, detalle con correo/rol/permisos, cancelación conservando el valor previo y guardados distintos por rol/ancho verificados por API. SUPER_ADMIN conserva contexto explícito; Recepción ve el rechazo de personal y vuelve al login al retirarse su sesión por API. Se ejecuta a390/1440px y comprueba acciones visibles/no tapadas y sidebar móvil cerrado inert/fuera del foco. Los procesos, contextos de navegador, servidor estático y fixture SQL se cierran al terminar; el operador de PostgreSQL temporal debe detenerlo en `finally`.

Evidencias sintéticas de pantalla: `gymvip-frontend/node_modules/.cache/gymvip-qa/authenticated-administration/`. Un resultado pendiente o fallido conserva su estado; no se confunde con los mocks de interfaz del CI. La firma/build de APK, dispositivos físicos, Azure autenticado, proveedores fiscales y entrega externa mantienen verificaciones propias.

Este incremento no crea una API nueva para trasladar personal entre empresas/sedes: el DTO administrativo actual edita perfil y rol. Los ensayos de aislamiento no acreditan una funcionalidad de traslado inexistente. No modifica permisos, infraestructura o pagos reales.
