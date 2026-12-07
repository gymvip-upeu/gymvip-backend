# Manifiesto Android del piloto

V66 registra la APK 1.1.18, build 20, ya publicada y firmada desde b84a394. El archivo oficial tiene 36.831.893 bytes y SHA-256 `a28a051feeb205dce577b3fc76ee8661546220a80cf8692cdcda006fbbe671eb`. El digest publicado en GitHub coincide con el archivo local verificado mediante apksigner y DEX.

`GET /api/v1/app/releases/latest` conserva el contrato público. Android/PRODUCTION selecciona el registro válido activo de mayor versión. La actualización se ofrece sin imponerla: mínimo soportado 1, mandatory false. Esto permite conservar colas históricas y actualizar sin desinstalar. iOS y otros canales conservan sus consultas independientes.

La migración no borra ni reescribe versiones previas. Un registro 20 con otro artefacto o política detiene la migración antes de sustituir información. Compara plataforma y canal sin distinguir mayúsculas, igual que la consulta pública, y rechaza varias variantes de plataforma para la misma versión. Un registro idéntico desactivado conserva esa decisión. El registro histórico 200 de ejemplo se sigue excluyendo por su checksum inválido.

El contrato PostgreSQL/HTTP se prueba en CI; compilar sus tests no acredita haber ejecutado esa integración localmente. El manifiesto de Azure seguirá sin anunciar la entrega hasta integrar y desplegar V66. Su disponibilidad en GitHub y en la landing no sustituye esa verificación.
