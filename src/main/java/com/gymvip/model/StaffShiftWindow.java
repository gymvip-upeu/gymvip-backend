package com.gymvip.model;
import java.time.*;

public record StaffShiftWindow(LocalDate date,LocalTime from,LocalTime to,LocalDateTime start,LocalDateTime end,String notes) {
    public static StaffShiftWindow parse(String day,String startText,String endText,String notes,Clock clock){
        LocalDate date;LocalTime from,to;
        try{if(day==null||!day.matches("\\d{4}-\\d{2}-\\d{2}")||startText==null||endText==null||!startText.matches("\\d{2}:\\d{2}(:00)?")||!endText.matches("\\d{2}:\\d{2}(:00)?"))throw new IllegalArgumentException();date=LocalDate.parse(day);from=LocalTime.parse(startText);to=LocalTime.parse(endText);}catch(RuntimeException invalid){throw new IllegalArgumentException("Selecciona fecha y horas válidas de Lima, con precisión de minutos.");}
        var today=LocalDate.now(clock.withZone(ZoneId.of("America/Lima")));
        if(date.isBefore(today.minusDays(1))||date.isAfter(today.plusDays(366)))throw new IllegalArgumentException("Selecciona una fecha desde ayer hasta366 días para un turno todavía vigente.");
        var start=date.atTime(from);var end=(to.isBefore(from)?date.plusDays(1):date).atTime(to);long minutes=Duration.between(start,end).toMinutes();
        if(minutes<15||minutes>960||!end.isAfter(LocalDateTime.ofInstant(clock.instant(),ZoneId.of("America/Lima"))))throw new IllegalArgumentException("El turno debe seguir vigente y durar entre15 minutos y16 horas. Una salida anterior corresponde al día siguiente.");
        String text=notes==null?"":notes.trim();if(text.length()>400||text.chars().anyMatch(c->Character.isISOControl(c)&&c!=10&&c!=13))throw new IllegalArgumentException("Las observaciones admiten hasta400 caracteres.");
        return new StaffShiftWindow(date,from,to,start,end,text);
    }
}
