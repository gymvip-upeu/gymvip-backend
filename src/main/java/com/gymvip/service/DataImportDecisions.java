package com.gymvip.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.dto.DataImportDtos.DataImportDecisionDto;
import java.util.*;
import static com.gymvip.service.DataImportServiceWorkbook.InputRow;

/** Corrections are data only: authorization and identity remain in the original workbook. */
final class DataImportDecisions {
    private static final Map<String, Set<String>> EDITABLE = Map.of(
        "INVENTARIO", Set.of("cantidad_inicial"),
        "EMPRESAS", Set.of("nombre"),
        "SEDES", Set.of("nombre","ciudad","distrito","direccion","telefono","capacidad"),
        "PERSONAL", Set.of("nombres","apellidos","telefono"),
        "MIEMBROS", Set.of("nombres","apellidos","pais","fecha_nacimiento","telefono"),
        "PLANES", Set.of("descripcion","duracion_dias","precio_pen","beneficios","condiciones"),
        "CLASES", Set.of("categoria","duracion_minutos","capacidad"),
        "PERFIL_COMERCIAL", Set.of("titular","frase","descripcion","servicios_json","horarios_json","fotos_json","referencia_ubicacion","whatsapp","instagram","sitio_web"));
    private static final String CELL_LENGTH_ERROR="Una celda supera el tamaño permitido.";
    private DataImportDecisions() {}
    static List<DataImportDecisionDto> parse(String json, ObjectMapper mapper) {
        if (json == null || json.isBlank()) return List.of();
        try {
            if (json.length() > 500_000) throw new IllegalArgumentException();
            List<DataImportDecisionDto> choices = mapper.readValue(json, new TypeReference<>() {});
            if (choices == null || choices.size() > 2000) throw new IllegalArgumentException();
            var sorted = new TreeMap<String,DataImportDecisionDto>();
            for (var choice : choices) {
                if (choice == null || !Set.of("CORRECT","EXCLUDE").contains(choice.action())
                    || !EDITABLE.containsKey(choice.sheetName()) || choice.rowNumber()<2 || choice.rowNumber()>2001) throw new IllegalArgumentException();
                var values = new TreeMap<String,String>();
                if (choice.fieldOverrides()!=null) for (var field:choice.fieldOverrides().entrySet()) {
                    if (!EDITABLE.get(choice.sheetName()).contains(field.getKey()) || field.getValue()==null || field.getValue().length()>15000) throw new IllegalArgumentException();
                    String value=field.getValue().trim();
                    if(field.getKey().equals("pais")) {
                        try { value=com.gymvip.validator.CountryCodes.normalize(value); }
                        catch(IllegalArgumentException invalid) { /* Keep invalid data for the typed row diagnostic. */ }
                    }
                    values.put(field.getKey(),value);
                }
                if (choice.action().equals("CORRECT") && values.isEmpty()) throw new IllegalArgumentException();
                String key=choice.sheetName()+":"+choice.rowNumber();
                if (sorted.putIfAbsent(key,new DataImportDecisionDto(choice.sheetName(),choice.rowNumber(),choice.action(),Collections.unmodifiableMap(values)))!=null) throw new IllegalArgumentException();
            }
            return List.copyOf(sorted.values());
        } catch (Exception invalid) { throw new IllegalArgumentException("Decisiones inválidas: usa CORRECT con campos permitidos o EXCLUDE, una decisión por fila."); }
    }
    static boolean hasCorrections(List<DataImportDecisionDto> choices) {
        return choices.stream().anyMatch(choice->choice.fieldOverrides()!=null && !choice.fieldOverrides().isEmpty());
    }
    static List<InputRow> apply(List<InputRow> rows,List<DataImportDecisionDto> choices) {
        var byKey=new HashMap<String,DataImportDecisionDto>();
        choices.forEach(choice->byKey.put(choice.sheetName()+":"+choice.rowNumber(),choice));
        var result=new ArrayList<InputRow>();
        for(var row:rows) {
            var choice=byKey.remove(row.key());
            var data=new LinkedHashMap<>(row.data());
            var errors=new ArrayList<>(row.errors());
            if(choice!=null && choice.fieldOverrides()!=null && !choice.fieldOverrides().isEmpty()) {
                data.putAll(choice.fieldOverrides());
                // Length depends on the proposed values; structural input errors remain authoritative.
                errors.removeIf(CELL_LENGTH_ERROR::equals);
                for(String value:data.values())if(value!=null && value.length()>15000)errors.add(CELL_LENGTH_ERROR);
            }
            result.add(new InputRow(row.sheet(),row.number(),data,List.copyOf(errors)));
        }
        if(!byKey.isEmpty())throw new IllegalArgumentException("Una decisión señala una fila fuera del archivo.");
        return List.copyOf(result);
    }
}
