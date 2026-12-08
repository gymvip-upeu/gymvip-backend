# Configuración multidisciplina · implementación pendiente de validación

El incremento de fase2 clasifica cada empresa mediante seis tipos: GYM, CROSSFIT, PILATES, YOGA, DANCE y MARTIAL_ARTS. Un tipo principal debe estar incluido en la lista de actividades, sin duplicados. No concede módulos, sedes, cuentas ni permisos; tampoco cambia licencias ni publica una ficha comercial.

V68 crea organization_business_profiles. Las empresas históricas quedan sin configurar, sin atribuirles una disciplina predeterminada. El perfil incluye organización, tipo principal, actividades y revisión. Su actualización registra un evento de auditoría dentro de la misma transacción.

| Operación | Contrato |
| --- | --- |
| GET /api/v1/public/business-types | Catálogo público de código, etiqueta y nombre de actividad. Sin datos de empresas. |
| GET /api/v1/organization/business-profile?organizationId=… | Perfil de la empresa autorizada. Sin configurar: configured=false, primaryType=null, disciplines=[], revision=0. |
| PUT /api/v1/organization/business-profile?organizationId=… | primaryType, disciplines y expectedRevision. El alta exige revisión0; el cambio exige la revisión actual. Devuelve perfil y revisión incrementada. |

Lectura: branches.read y rol SUPER_ADMIN, ADMIN_EMPRESA, GERENTE_GENERAL, GERENTE_SEDE o AUDITOR_EMPRESA. Escritura: branches.manage y SUPER_ADMIN, ADMIN_EMPRESA o GERENTE_GENERAL. Se conservan alias ADMIN, GERENTE y AUDITOR. SUPER_ADMIN debe seleccionar explícitamente una empresa; ninguna cuenta obtiene una empresa predeterminada por omisión. TenantScopeResolver comprueba el ámbito real, incluidas cuentas heredadas con sede.

El guardado usa comparación de revisión y devuelve409 cuando otra operación ya cambió el perfil. No hay reintento automático de escritura. Una configuración ausente se distingue de empresa inexistente404 y falta de autorización403. Los enteros de revisión se validan sin truncar decimales.

Este código y V68 no están aplicados en Azure. Pruebas, compilación y revisión final de este corte están DIFERIDAS por instrucción del propietario. No se certifica toda la gestión de familias, sesiones, estudiantes o reservas por ofrecer esta clasificación.
