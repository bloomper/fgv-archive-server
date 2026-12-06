/*
 * Copyright 2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package nu.fgv.archive.server.processing;

import nu.fgv.archive.server.util.data.SampleFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.zip.CRC32;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * PDFs are read page by page with a first-page preview; other documents' text is read with Tika.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
class ContentReaderTest {

    private final ContentReader reader = new ContentReader();
    @TempDir
    private Path folder;

    @Test
    void readsAPdfsPagesAndRendersItsFirstPage() throws IOException {
        final Path pdf = folder.resolve("manus.pdf");
        final Path preview = folder.resolve("previews/manus.png");

        SampleFiles.manuscript(pdf, "Cleopatra", "Original 1987", 4);

        final ContentReader.PdfContent content = reader.pdf(pdf, preview);
        final BufferedImage image = ImageIO.read(preview.toFile());

        assertThat(content.pages()).isEqualTo(4);
        assertThat(content.texts()).hasSize(4);
        assertThat(content.texts().get(0)).contains("Cleopatra").contains("Sida 1");
        assertThat(content.texts().get(2)).contains(SampleFiles.SEARCH_WORD).contains("Sida 3");
        assertThat(content.rendered()).isTrue();
        assertThat(image.getWidth()).isEqualTo(ContentReader.PREVIEW_WIDTH);
    }

    @Test
    void aScanHasNoText() throws IOException {
        final Path pdf = folder.resolve("scan.pdf");

        SampleFiles.scan(pdf, "Handskrivet");

        final ContentReader.PdfContent content = reader.pdf(pdf, folder.resolve("scan.png"));

        assertThat(content.pages()).isEqualTo(1);
        assertThat(content.texts().getFirst()).isBlank();
    }

    @Test
    void readsTheTextOfADocx() throws IOException {
        final Path docx = folder.resolve("manus.docx");

        SampleFiles.docx(docx, "Manus");

        assertThat(reader.text(docx)).contains(SampleFiles.SEARCH_WORD);
    }

    @Test
    void aLongNarrowPageMakesASmallPreview() {
        final float scale = ContentReader.previewScale(10, 100_000);

        assertThat(100_000 * scale).isLessThanOrEqualTo(ContentReader.PREVIEW_MAX_HEIGHT);
        assertThat(ContentReader.previewScale(100_000, 100_000) * 100_000 * ContentReader.previewScale(100_000, 100_000) * 100_000)
                .isLessThanOrEqualTo(ContentReader.PREVIEW_MAX_PIXELS);
        assertThat(ContentReader.previewScale(0, 10)).isEqualTo(1f);
    }

    @Test
    void anImageDeclaringHugeDimensionsIsRefusedBeforeItIsDecoded() throws IOException {
        final Path png = folder.resolve("bomb.png");

        Files.write(png, pngHeader(50_000, 50_000));

        assertThatThrownBy(() -> reader.imagePreview(png, folder.resolve("bomb-preview.png")))
                .isInstanceOf(IOException.class).hasMessageContaining("too large");
    }

    @Test
    void aLargeImageIsReadSubsampled() throws IOException {
        final Path png = folder.resolve("large.png");

        ImageIO.write(new BufferedImage(6000, 6000, BufferedImage.TYPE_INT_RGB), "png", png.toFile());

        assertThat(ContentReader.readBounded(png).getWidth()).isLessThan(6000);
        assertThat(reader.imagePreview(png, folder.resolve("large-preview.png"))).isTrue();
        assertThat(ImageIO.read(folder.resolve("large-preview.png").toFile()).getWidth()).isEqualTo(ContentReader.PREVIEW_WIDTH);
    }

    @Test
    void anAnimatedGifGetsAPreviewOfItsFirstFrame() throws IOException {
        final Path gif = folder.resolve("animated.gif");
        final Path preview = folder.resolve("animated-preview.png");

        animatedGif(gif, Color.RED, Color.BLUE);

        assertThat(reader.imagePreview(gif, preview)).isTrue();

        final BufferedImage image = ImageIO.read(preview.toFile());

        assertThat(new Color(image.getRGB(0, 0))).isEqualTo(Color.RED);
    }

    @Test
    void aWebpGetsAPreview() throws IOException {
        final Path webp = folder.resolve("pixel.webp");
        final Path preview = folder.resolve("pixel-preview.png");

        Files.write(webp, WEBP);

        assertThat(reader.imagePreview(webp, preview)).isTrue();
        assertThat(ImageIO.read(preview.toFile()).getWidth()).isEqualTo(1);
    }

    @Test
    void aHeicGetsAPreview() throws IOException {
        org.junit.jupiter.api.Assumptions.assumeTrue(nu.fgv.archive.server.util.image.ImageConversionTest.installed("heif-convert"),
                "heif-convert is not installed");

        final Path heic = Files.write(folder.resolve("IMG_0001.heic"), nu.fgv.archive.server.util.image.ImageConversionTest.heic());
        final Path preview = folder.resolve("heic-preview.png");

        assertThat(reader.imagePreview(heic, "image/heic", preview)).isTrue();
        assertThat(ImageIO.read(preview.toFile()).getWidth()).isEqualTo(32);
    }

    @Test
    void anSvgGetsAPreviewDrawnAtThePreviewWidth() throws IOException {
        org.junit.jupiter.api.Assumptions.assumeTrue(nu.fgv.archive.server.util.image.ImageConversionTest.installed("rsvg-convert"),
                "rsvg-convert is not installed");

        final Path svg = Files.writeString(folder.resolve("logo.svg"),
                "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 4 3\"><rect width=\"4\" height=\"3\" fill=\"red\"/></svg>");
        final Path preview = folder.resolve("svg-preview.png");

        assertThat(reader.imagePreview(svg, "image/svg+xml", preview)).isTrue();
        assertThat(ImageIO.read(preview.toFile()).getWidth()).isEqualTo(ContentReader.PREVIEW_WIDTH);
    }

    @Test
    void aHeicOrSvgThatCannotBeConvertedGetsNoPreviewInsteadOfFailing() throws IOException {
        final Path heic = Files.write(folder.resolve("broken.heic"),
                "\u0000\u0000\u0000\u0018ftypheic\u0000\u0000\u0000\u0000".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        final Path svg = Files.writeString(folder.resolve("broken.svg"), "<svg");

        assertThat(reader.imagePreview(heic, "image/heic", folder.resolve("a.png"))).isFalse();
        assertThat(reader.imagePreview(svg, "image/svg+xml", folder.resolve("b.png"))).isFalse();
        assertThat(folder.resolve("a.png")).doesNotExist();
    }

    /**
     * A lossless WebP of one pixel.
     */
    static final byte[] WEBP = Base64.getDecoder().decode("UklGRhoAAABXRUJQVlA4TA0AAAAvAAAAEAcQERGIiP4HAA==");

    /**
     * Writes a GIF with one frame of each colour.
     */
    static void animatedGif(final Path file, final Color... frames) throws IOException {
        final ImageWriter writer = ImageIO.getImageWritersByFormatName("gif").next();

        try (ImageOutputStream out = ImageIO.createImageOutputStream(file.toFile())) {
            writer.setOutput(out);
            writer.prepareWriteSequence(null);
            for (final Color colour : frames) {
                final BufferedImage frame = new BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB);
                final var graphics = frame.createGraphics();

                graphics.setColor(colour);
                graphics.fillRect(0, 0, 40, 30);
                graphics.dispose();
                writer.writeToSequence(new IIOImage(frame, null, null), null);
            }
            writer.endWriteSequence();
        } finally {
            writer.dispose();
        }
    }

    /**
     * The start of a PNG: its signature and a header chunk declaring the size, without any image data.
     */
    private static byte[] pngHeader(final int width, final int height) {
        final ByteBuffer ihdr = ByteBuffer.allocate(17).put("IHDR".getBytes(StandardCharsets.US_ASCII))
                .putInt(width).putInt(height).put((byte) 8).put((byte) 2).put((byte) 0).put((byte) 0).put((byte) 0);
        final CRC32 crc = new CRC32();

        crc.update(ihdr.array());
        return ByteBuffer.allocate(8 + 4 + 17 + 4)
                .put(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'})
                .putInt(13).put(ihdr.array()).putInt((int) crc.getValue()).array();
    }
}
