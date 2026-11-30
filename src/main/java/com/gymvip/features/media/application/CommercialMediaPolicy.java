package com.gymvip.features.media.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import java.net.URI;
import java.util.UUID;

public final class CommercialMediaPolicy {
    private CommercialMediaPolicy() {}
    public static boolean isManagedUrl(String url) {
        return url!=null && url.matches("/api/v1/public/media/[a-fA-F0-9]{8}-(?:[a-fA-F0-9]{4}-){3}[a-fA-F0-9]{12}");
    }
    public static void validate(ObjectMapper mapper,JdbcTemplate jdbc,UUID org,String services,String gallery,String reference) {
        if(reference!=null && reference.length()>600) throw new IllegalArgumentException("La referencia de ubicación admite hasta 600 caracteres.");
        if(services!=null && services.length()>100_000 || gallery!=null && gallery.length()>12_000) throw new IllegalArgumentException("Reduce los datos de la ficha comercial.");
        try {
            var items=mapper.readTree(services==null?"[]":services);
            if(!items.isArray() || items.size()>30) throw new IllegalArgumentException("Registra hasta treinta servicios.");
            for(var item:items) {
                if(!item.isObject() || !item.path("title").isTextual() || item.path("title").asText().isBlank() || item.path("title").asText().length()>120
                    || !item.path("description").isMissingNode() && (!item.path("description").isTextual() || item.path("description").asText().length()>1000))
                    throw new IllegalArgumentException("Cada servicio necesita un título de hasta 120 caracteres y descripción de hasta 1000.");
                if(item.hasNonNull("imageUrl")) image(jdbc,org,item.path("imageUrl").asText());
                if(item.hasNonNull("videoUrl") && !item.path("videoUrl").asText().isBlank()) https(item.path("videoUrl").asText());
            }
            var photos=mapper.readTree(gallery==null?"[]":gallery);
            if(!photos.isArray() || photos.size()>8) throw new IllegalArgumentException("Selecciona hasta ocho fotos.");
            for(var photo:photos) { if(!photo.isTextual()) throw new IllegalArgumentException("Selecciona una foto válida."); image(jdbc,org,photo.textValue()); }
        } catch(com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalArgumentException("Revisa los datos de servicios y fotos."); }
    }
    private static void image(JdbcTemplate jdbc,UUID org,String url) {
        if(url==null || url.isBlank()) return;
        if(isManagedUrl(url)) {
            UUID id=UUID.fromString(url.substring(url.lastIndexOf('/')+1));
            if(!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM managed_images WHERE id=? AND purpose='COMMERCIAL' AND organization_id=?)",Boolean.class,id,org)))
                throw new org.springframework.security.access.AccessDeniedException("La imagen no pertenece a la empresa seleccionada.");
        } else https(url);
    }
    private static void https(String value) {
        try {
            var uri=URI.create(value);
            if(value.length()>2000 || !"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost()==null || uri.getUserInfo()!=null) throw new IllegalArgumentException();
        } catch(IllegalArgumentException ex) { throw new IllegalArgumentException("Las referencias externas deben ser enlaces HTTPS válidos."); }
    }
}
