package com.gymvip.service;

import com.gymvip.dto.DataImportDtos.Diagnostic;
import com.gymvip.validator.DataImportRowValidation.FieldValidationException;

final class DataImportDiagnostics {
    private DataImportDiagnostics() {}
    static Diagnostic forError(RuntimeException error) {
        if(error instanceof FieldValidationException typed) return new Diagnostic(typed.field(),typed.code(),typed.getMessage(),typed.suggestion(),"NONE","Corregir el campo indicado y volver a validar.");
        String message=error.getMessage();
        String field=message!=null && message.matches("^[a-z_]{1,60}:.*")?message.substring(0,message.indexOf(':')):"";
        return new Diagnostic(field,"ROW_VALIDATION_ERROR",message,null,"NONE","Corregir los campos indicados y volver a validar.");
    }
    static Diagnostic forState(String state,String message) {
        return switch(state) {
            case "PENDING_APPROVAL" -> new Diagnostic("empresa_codigo","COMPANY_APPROVAL_REQUIRED",message,null,"COMPANY_APPROVAL","Abrir el procedimiento autorizado de afiliación y aprobación; conservar el archivo original y reanudar el lote tras la aprobación.");
            case "PENDING_TRAINER" -> new Diagnostic("entrenador_correo","TRAINER_ACTIVATION_REQUIRED",message,null,"TRAINER_ACTIVATION","Completar la activación individual del entrenador de esta sede y reanudar el lote.");
            case "EXCLUDED" -> new Diagnostic("","ROW_EXCLUDED",message,null,"NONE","Restaurar y volver a validar si debe incluirse.");
            case "DUPLICATE" -> new Diagnostic("","DUPLICATE_ROW",message,null,"IDENTITY","Revisar duplicados sin reasignar identidades existentes.");
            case "EXISTING" -> new Diagnostic("","ALREADY_EXISTS",message,null,"NONE","Se conserva el registro existente sin modificar.");
            case "ERROR" -> new Diagnostic("","ROW_VALIDATION_ERROR",message,null,"NONE","Corregir los campos indicados y volver a validar.");
            default -> new Diagnostic("","VALID_ROW",message,null,"NONE","Revisar la vista previa antes de confirmar.");
        };
    }
}
