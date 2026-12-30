# Continuidad · GYMVIP · backend

**Corte documental:** 28 de diciembre de 2026. **Estado general:** Desarrollo avanzado.

API de administración multiempresa y multisede, con Java/Spring, PostgreSQL y Flyway.

## Punto de partida

- **Carpeta principal.** `codex/gymvip-login-28d` en `c6efaa8`, con `graphify-out/` sin seguimiento.
- **Base con el avance citado.** `codex-worktrees/gymvip-backend-phase2` → `codex/gymvip-backend-fase-v` en `909000d`.
- Las referencias Git son las observadas localmente al preparar esta entrega. Las pruebas corresponden al commit y al ambiente indicados en los informes.

## Estado por frente

| Estado | Frente | Trabajo realizado y evidencia |
| --- | --- | --- |
| Completado en QA | Reservas y asistencia | 25 solicitudes concurrentes resultaron en 5 reservas y 20 en espera en `c6efaa8`. Fase III verificó 14 pruebas de asistencia/pagos y 86 migraciones. |
| Completado en QA | Ámbito de avisos | `11acaf0` agrega V87 para empresa, sede y destinatario enmascarado. 12 pruebas con PostgreSQL y 87 migraciones. Las filas históricas sin ámbito verificable quedan fuera del historial operativo. |
| Completado en QA | Integración con Comunicaciones | `909000d` con `8a5744c` pasó un escenario distribuido PostgreSQL/H2 con proveedor simulado, dos cortes, intento único y ámbito de empresa. |
| En inicio | Aceptación multisede y comercial | Faltan los recorridos GYM-B01 a GYM-B06: membresías, aislamiento, reservas, asistencia, pagos y reportes. |

## Roadmap para retomar

1. **P0.** Aplicar V87 sobre PostgreSQL temporal, comprobar historial de empresa/sede y repetir el puente con el JAR de Comunicaciones. Una reversión del binario conserva las columnas aditivas.
2. **P0.** Validar pagos y reservas con varios ámbitos y roles. Confirmar la elegibilidad de socios sin sede si se plantea cambiar la regla comercial existente.
3. **P1.** Completar membresías, asistencia, reportes y aceptación V7 autenticada antes de promover un candidato.

## Verificación y referencias

Logs `codex-worktrees/evidence/gymvip/` y [matriz V7](../documentos/GYM-VIP-V7/MATRIZ_CONTINUIDAD_ROADMAP.md). Ver [Comunicaciones](../gymvip-comunicaciones/CONTINUIDAD.md).

- [Dossier de entrega del 27 de diciembre](../../../AcostaDev-Auditoria/2026-12-23/ACOSTADEV_HANDOVER_2026-12-27/04_GYMVIP.md)
- [Fase V de Codex](../../codex-worktrees/RESULTADO_CODEX_FASE_V_DESARROLLO_FUNCIONAL_28D.md) · [Backlog con criterios de aceptación](../../codex-worktrees/CODEX_BACKLOG_VIVO.md) · [Índice de continuidad](../../CONTINUIDAD_PROYECTOS.md)

**Escala.** No iniciado = trabajo pendiente sin implementación registrada. En inicio = análisis, diseño o prototipo. En desarrollo = implementación parcial. Desarrollo avanzado = funciones principales implementadas con pruebas focalizadas. En validación / candidato de entrega = revisión identificada con evidencia y aceptación pendiente. Completado = alcance descrito con criterio de cierre aprobado. Bloqueado señala una dependencia concreta.
