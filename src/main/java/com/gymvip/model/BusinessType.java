package com.gymvip.model;

import java.util.Arrays;
import java.util.List;

/** Classification only: a discipline never grants a paid module or an authorization. */
public enum BusinessType {
    GYM("Gimnasio", "Entrenamiento"),
    CROSSFIT("CrossFit", "Sesión de CrossFit"),
    PILATES("Pilates", "Sesión de Pilates"),
    YOGA("Yoga", "Práctica de yoga"),
    DANCE("Danza", "Clase de danza"),
    MARTIAL_ARTS("Artes marciales", "Clase de artes marciales");

    private final String label;
    private final String activityLabel;

    BusinessType(String label, String activityLabel) {
        this.label = label;
        this.activityLabel = activityLabel;
    }

    public record Option(String code, String label, String activityLabel) { }

    public static List<Option> catalog() {
        return Arrays.stream(values()).map(type -> new Option(type.name(), type.label, type.activityLabel)).toList();
    }
}
