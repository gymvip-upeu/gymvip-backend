package com.gymvip.validator;

import java.text.Normalizer;
import java.util.*;

/** ISO 3166 alpha-2 from the JDK, with unambiguous Spanish/English CLDR names. */
public final class CountryCodes {
    private static final Set<String> ISO=Set.of(Locale.getISOCountries());
    private static final Map<String,String> NAMES=names();
    private CountryCodes() {}
    private static String key(String value){
        return Normalizer.normalize(value.trim(),Normalizer.Form.NFD).replaceAll("\\p{M}+","")
                .replaceAll("\\s+"," ").toUpperCase(Locale.ROOT);
    }
    private static Map<String,String> names(){
        var candidates=new HashMap<String,Set<String>>();
        for(String country:ISO)for(Locale language:List.of(Locale.forLanguageTag("es"),Locale.ENGLISH)){
            String name=Locale.of("",country).getDisplayCountry(language);
            candidates.computeIfAbsent(key(name),ignored->new HashSet<>()).add(country);
        }
        var result=new HashMap<String,String>();
        candidates.forEach((name,codes)->{if(codes.size()==1)result.put(name,codes.iterator().next());});
        return Map.copyOf(result);
    }
    /** Empty country retains the existing Peru default; unknown values never default. */
    public static String normalize(String value){
        if(value==null||value.isBlank())return "PE";
        String candidate=key(value);
        if(ISO.contains(candidate))return candidate;
        String recognized=NAMES.get(candidate);
        if(recognized==null)throw new IllegalArgumentException("El país no se reconoce. Usa un código ISO de dos letras válido, por ejemplo PE.");
        return recognized;
    }
}
