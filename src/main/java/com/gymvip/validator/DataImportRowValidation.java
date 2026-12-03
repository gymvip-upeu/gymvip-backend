package com.gymvip.validator;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.net.URI;
import java.time.*;
import java.util.*;

public final class DataImportRowValidation {
    private DataImportRowValidation() {}
    public static void validate(String sheet,Map<String,String> data,LocalDate today,LocalDateTime now,ObjectMapper mapper) {
        code(data,"empresa_codigo");
        if(Set.of("SEDES","PERSONAL","MIEMBROS","CLASES","INVENTARIO").contains(sheet))code(data,"sede_codigo");
        switch(sheet) {
            case "INVENTARIO"->{text(data,"codigo_barras",64,true);integer(data,"cantidad_inicial",1,100000);}
            case "EMPRESAS"->{text(data,"nombre",150,true);text(data,"ruc",30,true);if(!data.get("ruc").matches("[0-9]{11}"))fail("El RUC debe contener 11 dígitos.");email(data,"correo_contacto",true);}
            case "SEDES"->{text(data,"nombre",150,true);text(data,"ciudad",100,true);text(data,"distrito",100,true);text(data,"direccion",250,true);phone(data);integer(data,"capacidad",1,10000);}
            case "PERSONAL"->{text(data,"nombres",120,true);text(data,"apellidos",120,true);email(data,"correo",true);phone(data);data.put("rol",data.get("rol").toUpperCase(Locale.ROOT));text(data,"rol",50,true);}
            case "MIEMBROS"->{
                text(data,"nombres",100,true);text(data,"apellidos",100,true);email(data,"correo",false);phone(data);
                if(!data.get("correo").isBlank()&&!data.get("correo").matches("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$"))fail("correo: correo inválido.");
                String country;try{country=CountryCodes.normalize(data.get("pais"));}catch(IllegalArgumentException invalid){throw new FieldValidationException("pais","INVALID_COUNTRY_CODE",invalid.getMessage(),null);}data.put("pais",country);
                String type=data.get("tipo_documento").trim().toUpperCase(Locale.ROOT);if(type.equals("CE"))type="CARNET_EXTRANJERIA";data.put("tipo_documento",type);if(!Set.of("DNI","CARNET_EXTRANJERIA","PASAPORTE").contains(type))throw new FieldValidationException("tipo_documento","INVALID_DOCUMENT_TYPE","Tipo de documento no válido.",null);
                text(data,"numero_documento",50,true);data.put("numero_documento",data.get("numero_documento").toUpperCase(Locale.ROOT));if(country.equals("PE")&&type.equals("DNI")&&!data.get("numero_documento").matches("[0-9]{8}"))fail("El DNI peruano debe contener exactamente 8 dígitos en formato texto.");
                LocalDate birth;try{birth=LocalDate.parse(data.get("fecha_nacimiento"));}catch(Exception error){throw new IllegalArgumentException("Fecha de nacimiento no válida: usa YYYY-MM-DD.");}
                if(birth.isAfter(today.minusYears(18))||birth.isBefore(today.minusYears(120)))fail("La fecha de nacimiento debe corresponder a una persona de 18 a 120 años. Los menores requieren validación de representante fuera de este importador.");
            }
            case "PLANES"->{text(data,"nombre",120,true);text(data,"descripcion",500,false);text(data,"beneficios",1000,false);text(data,"condiciones",1500,false);integer(data,"duracion_dias",1,3650);try{var price=new BigDecimal(data.get("precio_pen"));if(price.signum()<=0||price.scale()>2||price.compareTo(new BigDecimal("9999999999.99"))>0)fail("El precio debe ser positivo, con hasta dos decimales.");}catch(NumberFormatException invalid){fail("Precio inválido: usa punto decimal y no incluyas el símbolo monetario.");}}
            case "CLASES"->{text(data,"titulo",140,true);text(data,"categoria",60,true);email(data,"entrenador_correo",true);integer(data,"duracion_minutos",15,480);integer(data,"capacidad",1,1000);try{if(!LocalDateTime.parse(data.get("inicio")).isAfter(now))fail("La clase debe tener una fecha y hora futura de Lima.");}catch(java.time.format.DateTimeParseException invalid){fail("Inicio de clase inválido: usa YYYY-MM-DDTHH:mm (hora de Lima).");}}
            case "PERFIL_COMERCIAL"->{
                text(data,"slug",100,true);if(!data.get("slug").matches("[a-z0-9]+(?:-[a-z0-9]+)*"))fail("El slug solo admite minúsculas, números y guiones entre palabras.");
                text(data,"titular",180,true);text(data,"frase",300,false);text(data,"descripcion",1500,false);text(data,"referencia_ubicacion",600,false);text(data,"whatsapp",40,false);text(data,"instagram",80,false);text(data,"sitio_web",200,false);https(data.get("sitio_web"));
                if(!data.get("whatsapp").isBlank()&&!data.get("whatsapp").matches("\\+?[0-9 ()-]{8,26}"))fail("Introduce un teléfono comercial válido con código de país.");
                if(!data.get("instagram").isBlank()&&!data.get("instagram").matches("@?[A-Za-z0-9._]{1,30}"))fail("Introduce solo el nombre de usuario de Instagram.");
                for(String field:List.of("servicios_json","fotos_json","horarios_json"))if(data.get(field).isBlank())data.put(field,field.equals("horarios_json")?"{}":"[]");
                try{
                    var services=mapper.readTree(data.get("servicios_json"));if(!services.isArray()||services.size()>30)fail("servicios_json debe ser una lista de hasta 30 servicios.");
                    for(var service:services){if(!service.isObject()||!service.path("title").isTextual()||service.path("title").asText().isBlank()||service.path("title").asText().length()>120||service.path("description").asText().length()>1000)fail("Cada servicio necesita título (hasta 120) y descripción (hasta 1000 caracteres).");for(String field:List.of("imageUrl","videoUrl")){String url=service.path(field).asText("");if(!url.isBlank()){if(field.equals("imageUrl")&&url.matches("/api/v1/public/media/[a-fA-F0-9-]{36}"))continue;https(url);}}}
                    var photos=mapper.readTree(data.get("fotos_json"));if(!photos.isArray()||photos.size()>8)fail("fotos_json debe ser una lista de hasta 8 fotos.");for(var photo:photos){if(!photo.isTextual())fail("Cada foto debe ser un enlace.");String url=photo.asText();if(!url.matches("/api/v1/public/media/[a-fA-F0-9-]{36}"))https(url);}
                    var hours=mapper.readTree(data.get("horarios_json"));if(!hours.isObject())fail("horarios_json debe ser un objeto por día.");
                    var names=hours.fieldNames();while(names.hasNext()){String day=names.next();if(!Set.of("monday","tuesday","wednesday","thursday","friday","saturday","sunday").contains(day)||!hours.get(day).isTextual())fail("Usa días monday a sunday y horarios de texto.");String value=hours.get(day).asText();if(value.length()>120)fail("Los horarios deben ser textos de hasta 120 caracteres.");if(value.equalsIgnoreCase("Cerrado"))continue;LocalTime previous=null;for(String interval:value.split("\\|",-1)){String[] pair=interval.trim().split("\\s*[-–]\\s*",-1);if(pair.length!=2)fail("Horario inválido: usa HH:mm - HH:mm y separa intervalos con |.");var open=LocalTime.parse(pair[0]);var close=LocalTime.parse(pair[1]);if(!close.isAfter(open)||previous!=null&&open.isBefore(previous))fail("Los intervalos deben estar ordenados, sin solaparse, y cerrar después de abrir.");previous=close;}}
                }catch(IllegalArgumentException error){throw error;}catch(Exception invalid){fail("Los servicios, fotos u horarios contienen JSON o fechas no válidos.");}
            }
            default->fail("Hoja no compatible.");
        }
    }
    private static void code(Map<String,String> data,String field){text(data,field,60,true);if(!data.get(field).matches("[a-z0-9][a-z0-9-]*"))fail(field+": usa el código en minúsculas del contexto autorizado.");}
    private static void text(Map<String,String> data,String field,int max,boolean required){String value=data.getOrDefault(field,"");if(required&&value.isBlank()||value.length()>max)fail(field+": "+(required?"es obligatorio y ":"")+"admite hasta "+max+" caracteres.");}
    private static void email(Map<String,String> data,String field,boolean required){text(data,field,150,required);String value=data.get(field);if(!value.isBlank()&&!value.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$"))fail(field+": correo inválido.");}
    private static void phone(Map<String,String> data){String value=data.getOrDefault("telefono","");if(!value.isBlank()&&!value.matches("[+0-9 -]{7,20}"))fail("El teléfono debe contener entre 7 y 20 caracteres de número, espacio, guion o +.");}
    private static void integer(Map<String,String> data,String field,int min,int max){try{int value=Integer.parseInt(data.get(field));if(value<min||value>max)fail(field+": debe estar entre "+min+" y "+max+".");}catch(NumberFormatException invalid){fail(field+": ingresa un número entero.");}}
    private static void https(String value){if(value==null||value.isBlank())return;try{var uri=new URI(value);if(!"https".equalsIgnoreCase(uri.getScheme())||uri.getHost()==null||uri.getUserInfo()!=null)fail("Los enlaces públicos deben usar HTTPS y no incluir credenciales.");}catch(java.net.URISyntaxException invalid){fail("Enlace HTTPS inválido.");}}
    private static void fail(String message){throw new IllegalArgumentException(message);}
    public static final class FieldValidationException extends IllegalArgumentException {
        private final String field,code,suggestion;
        public FieldValidationException(String field,String code,String message,String suggestion){super(message);this.field=field;this.code=code;this.suggestion=suggestion;}
        public String field(){return field;}
        public String code(){return code;}
        public String suggestion(){return suggestion;}
    }
}
