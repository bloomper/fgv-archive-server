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

package nu.fgv.archive.server.file;

import nu.fgv.archive.server.util.data.SampleFiles;
import nu.fgv.archive.server.util.error.BadRequestException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Base64;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Files are accepted by their content, not their names.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
class FileTypesTest {

    private final FileTypes types = new FileTypes();
    @TempDir
    private Path folder;

    @Test
    void acceptsTheArchivesFormats() throws IOException {
        final Path pdf = folder.resolve("Trumpet 1.pdf");
        final Path docx = folder.resolve("Manus.docx");
        final Path xml = folder.resolve("Melodi.musicxml");
        final Path midi = folder.resolve("Melodi.mid");
        final Path text = folder.resolve("Anteckningar.txt");

        SampleFiles.music(pdf, "Ouvertyr", "Trumpet 1", 1, 1);
        SampleFiles.docx(docx, "Manus");
        SampleFiles.musicXml(xml, "Melodi");
        SampleFiles.midi(midi);
        Files.writeString(text, "Repliker att stryka i andra akten.", StandardCharsets.UTF_8);

        assertThat(types.detect(pdf, "Trumpet 1.pdf")).isEqualTo(new FileTypes.Detected(FileTypes.PDF, "pdf"));
        assertThat(types.detect(docx, "Manus.docx")).isEqualTo(new FileTypes.Detected(FileTypes.DOCX, "docx"));
        assertThat(types.detect(xml, "Melodi.musicxml").extension()).isEqualTo("musicxml");
        assertThat(types.detect(midi, "Melodi.mid")).isEqualTo(new FileTypes.Detected(FileTypes.MIDI, "mid"));
        assertThat(types.detect(text, "Anteckningar.txt")).isEqualTo(new FileTypes.Detected(FileTypes.TEXT, "txt"));
        // The content decides: a PDF named .doc is stored as a PDF
        assertThat(types.detect(pdf, "Trumpet 1.doc")).isEqualTo(new FileTypes.Detected(FileTypes.PDF, "pdf"));
    }

    @Test
    void acceptsJpegPngWebpGifAndTiffImages() throws IOException {
        final BufferedImage image = new BufferedImage(4, 3, BufferedImage.TYPE_INT_RGB);

        for (final String format : new String[]{"jpg", "png", "gif", "tiff"}) {
            ImageIO.write(image, format, folder.resolve("scan." + format).toFile());
        }
        Files.write(folder.resolve("scan.webp"),
                Base64.getDecoder().decode("UklGRhoAAABXRUJQVlA4TA0AAAAvAAAAEAcQERGIiP4HAA=="));

        assertThat(types.detect(folder.resolve("scan.jpg"), "scan.jpg")).isEqualTo(new FileTypes.Detected(FileTypes.JPEG, "jpg"));
        assertThat(types.detect(folder.resolve("scan.png"), "scan.png")).isEqualTo(new FileTypes.Detected(FileTypes.PNG, "png"));
        assertThat(types.detect(folder.resolve("scan.webp"), "scan.webp")).isEqualTo(new FileTypes.Detected(FileTypes.WEBP, "webp"));
        assertThat(types.detect(folder.resolve("scan.gif"), "scan.gif")).isEqualTo(new FileTypes.Detected(FileTypes.GIF, "gif"));
        assertThat(types.detect(folder.resolve("scan.tiff"), "scan.tiff")).isEqualTo(new FileTypes.Detected(FileTypes.TIFF, "tiff"));
        // A GIF named as something else is stored as a GIF
        assertThat(types.detect(folder.resolve("scan.gif"), "scan.png")).isEqualTo(new FileTypes.Detected(FileTypes.GIF, "gif"));
        for (final String type : new String[]{FileTypes.JPEG, FileTypes.PNG, FileTypes.WEBP, FileTypes.GIF, FileTypes.TIFF}) {
            assertThat(FileTypes.isImage(type)).isTrue();
            assertThat(FileTypes.isInline(type)).isTrue();
            assertThat(FileTypes.servedType(type)).isEqualTo(type);
        }
    }

    @Test
    void acceptsHeicAndSafeSvgImagesAndShowsSvgInline() throws IOException {
        final Path heic = folder.resolve("IMG_0001.HEIC");
        final Path svg = folder.resolve("logo.svg");

        try (java.io.InputStream in = java.util.Objects.requireNonNull(getClass().getResourceAsStream("/image.heic"))) {
            Files.write(heic, in.readAllBytes());
        }
        Files.writeString(svg, "<?xml version=\"1.0\"?>\n<svg xmlns=\"http://www.w3.org/2000/svg\"><rect width=\"1\" height=\"1\"/></svg>");

        assertThat(types.detect(heic, "IMG_0001.HEIC")).isEqualTo(new FileTypes.Detected(FileTypes.HEIC, "heic"));
        assertThat(types.detect(svg, "logo.svg")).isEqualTo(new FileTypes.Detected(FileTypes.SVG, "svg"));
        assertThat(FileTypes.isImage(FileTypes.HEIC)).isTrue();
        assertThat(FileTypes.isInline(FileTypes.HEIC)).isTrue();
        assertThat(FileTypes.isImage(FileTypes.SVG)).isTrue();
        assertThat(FileTypes.isInline(FileTypes.SVG)).isTrue();
        assertThat(FileTypes.servedType(FileTypes.SVG)).isEqualTo("image/svg+xml");
    }

    @Test
    void refusesAnSvgWithAScriptOrAnExternalReference() throws IOException {
        final Path script = Files.writeString(folder.resolve("script.svg"),
                "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>");
        final Path external = Files.writeString(folder.resolve("external.svg"),
                "<svg xmlns=\"http://www.w3.org/2000/svg\"><image href=\"https://example.com/a.png\"/></svg>");

        assertThatThrownBy(() -> types.detect(script, "script.svg")).isInstanceOf(BadRequestException.class)
                .hasFieldOrPropertyWithValue("detailMessageCode", "error.file.svg");
        assertThatThrownBy(() -> types.detect(external, "external.svg")).isInstanceOf(BadRequestException.class)
                .hasFieldOrPropertyWithValue("detailMessageCode", "error.file.svg");
    }

    @Test
    void refusesOtherTypesWhateverTheirName() throws IOException {
        final Path program = folder.resolve("Partitur.pdf");

        Files.write(program, SampleFiles.disallowed());

        assertThatThrownBy(() -> types.detect(program, "Partitur.pdf")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> types.detect(program, "Partitur.sib")).isInstanceOf(BadRequestException.class);
    }

    @Test
    void keepsWorkingFilesByContentAndExtensionButNotPostScript() throws IOException {
        final Path psd = folder.resolve("Affisch.psd");
        final Path zip = folder.resolve("Underlag.zip");
        final Path eps = folder.resolve("Logga.eps");

        Files.write(psd, new byte[]{'8', 'B', 'P', 'S', 0, 1, 0, 0, 0, 0, 0, 0, 0, 3, 0, 0, 0, 4, 0, 0, 0, 4, 0, 8, 0, 3});
        try (java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream(Files.newOutputStream(zip))) {
            out.putNextEntry(new java.util.zip.ZipEntry("a.txt"));
            out.write("a".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        Files.writeString(eps, "%!PS-Adobe-3.0 EPSF-3.0\n%%BoundingBox: 0 0 10 10\n");

        assertThat(types.detect(psd, "Affisch.psd")).isEqualTo(new FileTypes.Detected("image/vnd.adobe.photoshop", "psd"));
        assertThat(types.detect(zip, "Underlag.zip")).isEqualTo(new FileTypes.Detected("application/zip", "zip"));
        assertThat(FileTypes.isInline("image/vnd.adobe.photoshop")).isFalse();
        assertThat(FileTypes.servedType("image/vnd.adobe.photoshop")).isEqualTo(FileTypes.OCTET_STREAM);
        // The extension has to fit the content
        assertThatThrownBy(() -> types.detect(psd, "Affisch.exe")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> types.detect(eps, "Logga.eps")).isInstanceOf(BadRequestException.class);
    }
}
