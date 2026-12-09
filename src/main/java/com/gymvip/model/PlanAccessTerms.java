package com.gymvip.model;

/** Conditions belong to a plan version, never to its marketing name. */
public record PlanAccessTerms(Mode mode, int maxMembers, Integer includedSessions) {
    public enum Mode { INDIVIDUAL, FAMILY, STUDENT, SESSIONS, CORPORATE }

    public PlanAccessTerms {
        if (mode == null) throw new IllegalArgumentException("Selecciona una modalidad de plan.");
        if (mode == Mode.FAMILY) {
            if (maxMembers < 2 || maxMembers > 20 || includedSessions != null) {
                throw new IllegalArgumentException("El plan familiar admite entre 2 y 20 personas, incluido el titular, sin paquete de sesiones.");
            }
        } else if (mode == Mode.CORPORATE) {
            if (maxMembers < 1 || maxMembers > 200 || includedSessions != null) {
                throw new IllegalArgumentException("El contrato corporativo admite de 1 a 200 beneficiarios nominados, sin paquete de sesiones.");
            }
        } else if (maxMembers != 1) {
            throw new IllegalArgumentException("Esta modalidad corresponde a una sola persona.");
        }
        if (mode == Mode.SESSIONS) {
            if (includedSessions == null || includedSessions < 1 || includedSessions > 10000) {
                throw new IllegalArgumentException("Indica entre 1 y 10000 sesiones por período.");
            }
        } else if (includedSessions != null) {
            throw new IllegalArgumentException("Las sesiones solo se configuran para la modalidad por sesiones.");
        }
    }

    public static PlanAccessTerms individual() { return new PlanAccessTerms(Mode.INDIVIDUAL, 1, null); }

    public String description() {
        return switch (mode) {
            case INDIVIDUAL -> "Acceso individual durante el período contratado.";
            case FAMILY -> "Acceso familiar para hasta " + maxMembers + " personas, incluido titular; beneficiarios nominados por período y misma sede.";
            case CORPORATE -> "Contrato corporativo para hasta " + maxMembers + " beneficiarios nominados por período y misma sede; pago centralizado. El pagador necesita una nominación propia para acceder.";
            case STUDENT -> "Acceso estudiantil individual sujeto a acreditación verificada para todo el período contratado.";
            case SESSIONS -> includedSessions + " sesiones por período; una por asistencia diaria, sin acumulación fuera de su vigencia. Excepción a la fecha de renovación: un paquete agotado puede reponerse desde hoy con nueva compra, sin borrar períodos anteriores. Reservar clase no consume sesión.";
        };
    }
}
