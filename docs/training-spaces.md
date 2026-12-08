# Espacios de entrenamiento · implementación pendiente de validación

V69 agrega training_spaces por sede y un space_id opcional en gym_classes. Conserva todas las clases históricas sin espacio y el flujo existente de reservas/listas de espera. Una clave compuesta impide relacionar una clase con una sala de otra sede.

| Operación | Datos / autorización |
| --- | --- |
| GET /api/v1/training/spaces?organizationId=…&branchId=… | Lista de espacios de una sede autorizada; training.classes.manage o training.classes.roster. |
| POST /api/v1/training/spaces?organizationId=…&branchId=… | name y capacity entero1–1000, sin superar el aforo de sede; branches.manage. Genera código ESP- seguido de6 caracteres. |
| PUT /api/v1/training/spaces/{id}?organizationId=…&branchId=… | name, capacity, status ACTIVO/INACTIVO y expectedRevision; branches.manage. |
| POST /api/v1/training/classes | Campo adicional opcional spaceId. Conserva el permiso training.classes.manage. |

La empresa y sede se comprueban en TenantScopeResolver. SUPER_ADMIN debe elegir empresa; una sala se consulta/modifica solo dentro de la sede seleccionada. El código es generado por el servidor y los nombres son únicos dentro de una sede. No hay eliminación física: la inactivación preserva las clases históricas.

Al asignar una sala a una clase, la transacción bloquea la fila del espacio y comprueba actividad, sede, aforo y superposición horaria. La intersección se calcula como inicioA < finB e inicioB < finA: dos clases contiguas pueden usar la misma sala. La edición de sala utiliza ese mismo bloqueo; no permite inactivar ni reducir aforo contra clases pendientes o en curso incompatibles. La edición exige la revisión actual y deja auditoría.

El listado de clases agrega spaceId y spaceName opcionales. El cliente debe tolerar su ausencia. En web, los espacios se administran en entrenamiento, con formulario y confirmación; errores de espacios no eliminan las clases ni las rutinas. Las clases sin sala continúan siendo una opción. No se han introducido cobros, CPE ni otra cola de espera.

Pruebas, concurrencia real, compatibilidad móvil, compilación y revisión final de este corte: NO EJECUTADO por instrucción de diferirlas al cierre. V69 no aplicada en Azure. La protección implementada debe comprobarse en la campaña final, no se considera evidencia de disponibilidad por existir el código.
