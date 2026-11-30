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
                int limit=Math.min(maximum,2*1024*1024);
                var output = new ByteArrayOutputStream();
                double scale=Math.min(1.0,1920.0/Math.max(width,height));
                do {
                    int targetWidth=Math.max(1,(int)Math.round(width*scale));
                    int targetHeight=Math.max(1,(int)Math.round(height*scale));
                    var normalized=new java.awt.image.BufferedImage(targetWidth,targetHeight,
                        actual.equals("image/png")?java.awt.image.BufferedImage.TYPE_INT_ARGB:java.awt.image.BufferedImage.TYPE_INT_RGB);
                    var graphics=normalized.createGraphics();
                    try {
                        graphics.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                        graphics.drawImage(image,0,0,targetWidth,targetHeight,null);
                    } finally { graphics.dispose(); }
                    output.reset();ImageIO.write(normalized,format,output);
                    if(output.size()<=limit) break;
                    scale*=0.75;
                    if(targetWidth<16 || targetHeight<16) throw new IllegalArgumentException("Reduce el tamaño de la imagen.");
                } while(true);
                return new Image(output.toByteArray(), actual);
            } finally { reader.dispose(); }
        } catch (java.io.IOException ex) {
            throw new IllegalArgumentException("No se pudo leer la imagen. Selecciona otro archivo.");
        }
    }
}
