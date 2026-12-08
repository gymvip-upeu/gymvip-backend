# Analítica operativa y modalidades propias · corte local

Código NO VALIDADO en Desarrollo-de-gym-multiempresa. Sin migración nueva; depende de V70–V77 locales. No pruebas/build/CI, accesos a producción, cobros reales o publicación en este corte.

## Analítica

GET /api/v1/analytics/operations: JWT/reports.read y rol de dirección, auditoría o contabilidad. TenantScopeResolver decide empresa y sede; SUPER_ADMIN requiere empresa explícita y consulta, soporte/miembros rechazados. GERENTE_SEDE no amplía alcance por combinarse con un rol corporativo; SUPER_ADMIN conserva consulta global explícita. Fechas from/until Lima, rango inclusive hasta93 días y sin futuro. Respuestas no-store.

branchId puede omitirse: para roles de sede el resolver fija su sede asignada; solo el alcance corporativo permite todas las sedes. No se interpreta la ausencia de ámbito de una cuenta heredada como acceso global.

Comparación solo de sedes ACTIVO. Miembros activos/vencimientos/ausencia son snapshots actuales; visitas/visitantes únicos/mapa horario usan período aplicado y sede actual del miembro. No se inventó sede física histórica ni se infiere aforo. Vencimientos: miembros activos con membresía directa VIGENTE iniciada y end_date entre hoy y7 días; no equivale a toda cobertura familiar. Ausencia: miembro ACTIVO registrado antes del corte de14 días sin asistencia desde ese corte hasta el instante de consulta; no predice abandono.

payments.read habilita finance; de lo contrario null. Flujos: registro SANDBOX único, fecha propia de cobro/devolución, saldo puede ser negativo, sin sumar caja ni membresías. Colas actuales: revisión vigente, verificados SANDBOX sin registro y cajas SANDBOX abiertas; arqueos con diferencia usan fecha de cierre del período. inventory.read habilita saldo retenido agregado de V77, si no null. Agregados independientes por sede evitan fanout. NOT_AVAILABLE fiscal y NOT_VERIFIED banco son puertas pendientes, no estados acreditados de un proveedor.

DashboardService conserva DTO y alcance, sustituyendo los7 COUNT diarios del resumen semanal por una consulta agrupada. No se midió latencia ni se acreditó equivalencia ejecutada todavía.

## Modalidades del propio socio

GET /api/v1/member-app/membership-access: solo CLIENTE, contraseña temporal ya cambiada. No acepta identificador/empresa/sede solicitados. MemberWorkspaceService y memberScope resuelven ficha/cuenta/sede y la vista V70 determina eligibleToday, incluyendo acreditación y saldo. No retorna evidencias, nombres/contactos familiares o facultades para asignar derechos. Cuenta/sede/fecha vinculan la instantánea móvil.

Hasta30 períodos propios y30 de beneficiario, historyLimited advierte posible truncamiento. Titular familiar recibe cantidad activa asignada incluido él, no identidades; beneficiario solo su período. Sesiones incluye contrato/usadas/restantes; fechas son inicio inclusive y endExclusive. Historial no se interpreta como autorización actual. no-store y transacción de lectura repetible.

Las pruebas de identidades/ámbitos, modalidades, fechas, permisos, fanout, flujo negativo, rollback/carreras y render/caches están pendientes en la matriz central del roadmap. No se declaró ninguna fase completa.
