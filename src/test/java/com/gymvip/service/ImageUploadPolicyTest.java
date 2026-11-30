package com.gymvip.service;

import com.gymvip.features.media.application.ImageUploadPolicy;
import org.junit.jupiter.api.Test;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import static org.junit.jupiter.api.Assertions.*;

class ImageUploadPolicyTest {
    @Test void validatesActualImageAndNormalizesUntrustedMetadata() throws Exception {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", out);
        var result = ImageUploadPolicy.normalize(out.toByteArray(), "image/png", 2 * 1024 * 1024);
        assertEquals("image/png", result.contentType());
        assertNotNull(ImageIO.read(new java.io.ByteArrayInputStream(result.bytes())));
    }
    @Test void rejectsActiveContentEvenWhenClaimedAsAnImage() {
        assertThrows(IllegalArgumentException.class, () -> ImageUploadPolicy.normalize(
                "<svg onload='alert(1)'/>".getBytes(), "image/png", 1024));
    }
    @Test void rejectsOversizeAndMismatchedMime() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> ImageUploadPolicy.normalize(new byte[1025], "image/png", 1024));
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", out);
        assertThrows(IllegalArgumentException.class, () -> ImageUploadPolicy.normalize(out.toByteArray(), "image/jpeg", 1024));
    }

    @Test void publicationImagesFitTheMobileDownloadLimitAndPreserveAspectRatio() throws Exception {
        var source = new BufferedImage(2600, 1300, BufferedImage.TYPE_INT_RGB);
        var out = new ByteArrayOutputStream(); ImageIO.write(source, "png", out);
        var result = ImageUploadPolicy.normalize(out.toByteArray(), "image/png", 5 * 1024 * 1024);
        var decoded = ImageIO.read(new java.io.ByteArrayInputStream(result.bytes()));
        assertTrue(result.bytes().length <= 2 * 1024 * 1024);
        assertTrue(decoded.getWidth() <= 1920);
        assertEquals(2.0, (double) decoded.getWidth() / decoded.getHeight(), .01);
    }
}
