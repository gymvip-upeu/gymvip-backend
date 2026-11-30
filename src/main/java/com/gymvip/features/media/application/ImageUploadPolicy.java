package com.gymvip.features.media.application;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

/** Decode and re-encode raster images: never persist active content or client metadata. */
public final class ImageUploadPolicy {
    private ImageUploadPolicy() {}
    public record Image(byte[] bytes, String contentType) {}
    public static Image normalize(byte[] input, String declaredType, int maximum) {
        if (input == null || input.length == 0 || input.length > maximum)
            throw new IllegalArgumentException("La imagen está vacía o supera el tamaño permitido.");
        if (!"image/png".equals(declaredType) && !"image/jpeg".equals(declaredType))
            throw new IllegalArgumentException("Selecciona una imagen PNG o JPEG.");
        try (var stream = ImageIO.createImageInputStream(new ByteArrayInputStream(input))) {
            var readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) throw new IllegalArgumentException("El archivo no es una imagen válida.");
            var reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                String format = reader.getFormatName().toLowerCase(java.util.Locale.ROOT);
                String actual = format.equals("png") ? "image/png" : format.equals("jpeg") ? "image/jpeg" : "";
                if (!actual.equals(declaredType)) throw new IllegalArgumentException("El formato de la imagen no coincide con su contenido.");
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width < 1 || height < 1 || width > 4096 || height > 4096 || (long) width * height > 12_000_000)
                    throw new IllegalArgumentException("Usa una imagen de hasta 4096 píxeles por lado y 12 megapíxeles.");
                var image = reader.read(0);
                var output = new ByteArrayOutputStream();
                ImageIO.write(image, format, output);
                if (output.size() > maximum) throw new IllegalArgumentException("Reduce el tamaño de la imagen.");
                return new Image(output.toByteArray(), actual);
            } finally { reader.dispose(); }
        } catch (java.io.IOException ex) {
            throw new IllegalArgumentException("No se pudo leer la imagen. Selecciona otro archivo.");
        }
    }
}
