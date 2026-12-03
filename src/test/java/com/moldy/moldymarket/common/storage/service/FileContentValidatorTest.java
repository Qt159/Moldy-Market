package com.moldy.moldymarket.common.storage.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class FileContentValidatorTest {

    private final FileContentValidator validator = new FileContentValidator();

    @Test
    void acceptsMp4AndWebmContainerSignaturesAndRejectsMismatches() throws Exception {
        byte[] mp4 = new byte[12];
        mp4[4] = 'f'; mp4[5] = 't'; mp4[6] = 'y'; mp4[7] = 'p';
        validator.validate("video/mp4", new java.io.ByteArrayInputStream(mp4));

        byte[] webm = {(byte) 0x1A, 0x45, (byte) 0xDF, (byte) 0xA3};
        validator.validate("video/webm", new java.io.ByteArrayInputStream(webm));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> validator.validate("video/mp4",
                new java.io.ByteArrayInputStream(webm)))
                .isInstanceOf(FileContentValidator.InvalidFileContentException.class);
    }

    @Test
    void validateAcceptsValidMp4Signature() {
        byte[] mp4Header = new byte[] {
                0x00, 0x00, 0x00, 0x18,
                'f', 't', 'y', 'p',
                'm', 'p', '4', '2'
        };

        assertDoesNotThrow(() -> validator.validate("video/mp4", new ByteArrayInputStream(mp4Header)));
    }

    @Test
    void validateRejectsInvalidMp4Signature() {
        byte[] fakeMp4 = new byte[] {
                0x00, 0x00, 0x00, 0x18,
                'n', 'o', 'p', 'e',
                0x00, 0x00, 0x00, 0x00
        };

        assertThrows(
                FileContentValidator.InvalidFileContentException.class,
                () -> validator.validate("video/mp4", new ByteArrayInputStream(fakeMp4)));
    }

    @Test
    void validateAcceptsValidWebmSignature() {
        byte[] webmHeader = new byte[] {
                0x1A, 0x45, (byte) 0xDF, (byte) 0xA3,
                0x01, 0x00, 0x00, 0x00,
                0x00, 0x00, 0x00, 0x1F
        };

        assertDoesNotThrow(() -> validator.validate("video/webm", new ByteArrayInputStream(webmHeader)));
    }

    @Test
    void validateRejectsInvalidWebmSignature() {
        byte[] fakeWebm = new byte[] {
                0x00, 0x01, 0x02, 0x03,
                0x04, 0x05, 0x06, 0x07,
                0x08, 0x09, 0x0A, 0x0B
        };

        assertThrows(
                FileContentValidator.InvalidFileContentException.class,
                () -> validator.validate("video/webm", new ByteArrayInputStream(fakeWebm)));
    }

    @Test
    void acceptsDecodedJpegPngAndWebpImages() throws Exception {
        for (String format : new String[] {"jpeg", "png", "webp"}) {
            byte[] image = encodedImage(format);
            assertDoesNotThrow(() -> validator.validate("image/" + format,
                    new ByteArrayInputStream(image)), format);
        }
    }

    @Test
    void rejectsMimeSignatureMismatchAndCorruptWebp() throws Exception {
        byte[] jpeg = encodedImage("jpeg");
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> validator.validate("image/webp", new ByteArrayInputStream(jpeg)))
                .isInstanceOf(FileContentValidator.InvalidFileContentException.class);

        byte[] corruptWebp = new byte[] {
                'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P', 0, 0, 0, 0
        };
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> validator.validate("image/webp", new ByteArrayInputStream(corruptWebp)))
                .isInstanceOf(FileContentValidator.InvalidFileContentException.class);
    }

    private byte[] encodedImage(String format) throws Exception {
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 0xff336699);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        boolean written = ImageIO.write(image, format, output);
        image.flush();
        org.assertj.core.api.Assertions.assertThat(written)
                .as("ImageIO writer available for %s", format).isTrue();
        return output.toByteArray();
    }
}
