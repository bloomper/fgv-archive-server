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

import nu.fgv.archive.server.util.error.BadRequestException;
import nu.fgv.archive.server.util.image.SafeSvg;
import org.apache.tika.Tika;
import org.apache.tika.io.TikaInputStream;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The types the archive accepts, checked by content with Apache Tika, never by name alone (product spec 4.3): PDF,
 * documents (DOC, DOCX, ODT, RTF, TXT, TeX), notation (MusicXML, MuseScore, Sibelius, Finale, Dorico, and by configuration
 * NoteWorthy, Guitar Pro, Capella), MIDI and images (JPEG, PNG,
 * WebP, GIF, TIFF, HEIC/HEIF, SVG; an SVG only when {@link SafeSvg} finds it free of script and external references).
 * Working files (Photoshop, Illustrator, InDesign, CorelDRAW, DWG, Sibelius, Finale, Guitar Pro, spreadsheets, zip and a few
 * more, see {@code KEPT}) are kept by content and extension, never shown. Notation formats that Tika does not know are accepted by their extension only when their content is a zip
 * archive, XML or unknown binary, never when it is something Tika recognises as another type.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Component
public class FileTypes {

    public static final String PDF = "application/pdf";
    public static final String OCTET_STREAM = "application/octet-stream";
    public static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    public static final String ODT = "application/vnd.oasis.opendocument.text";
    public static final String RTF = "application/rtf";
    public static final String DOC = "application/msword";
    public static final String TEX = "application/x-tex";
    public static final String TEXT = "text/plain";
    public static final String MUSICXML = "application/vnd.recordare.musicxml+xml";
    public static final String MIDI = "audio/midi";
    public static final String JPEG = "image/jpeg";
    public static final String PNG = "image/png";
    public static final String WEBP = "image/webp";
    public static final String GIF = "image/gif";
    public static final String TIFF = "image/tiff";
    public static final String HEIC = "image/heic";
    public static final String HEIF = "image/heif";
    public static final String SVG = SafeSvg.MEDIA_TYPE;
    /**
     * The largest SVG taken: it is checked as text, in memory.
     */
    static final long MAX_SVG = 20L * 1024 * 1024;

    /**
     * Types Tika recognises, with the extension a file of the type gets when its name has none of the type's.
     */
    private static final Map<String, List<String>> KNOWN = Map.ofEntries(
            Map.entry(PDF, List.of("pdf")),
            Map.entry(DOCX, List.of("docx")),
            Map.entry("application/x-tika-ooxml", List.of("docx")),
            Map.entry(ODT, List.of("odt")),
            Map.entry(RTF, List.of("rtf")),
            Map.entry(DOC, List.of("doc")),
            Map.entry("application/x-tika-msoffice", List.of("doc")),
            Map.entry(TEX, List.of("tex")),
            Map.entry(TEXT, List.of("txt")),
            Map.entry(MUSICXML, List.of("musicxml", "xml")),
            Map.entry("application/vnd.recordare.musicxml", List.of("mxl")),
            Map.entry(MIDI, List.of("mid", "midi")),
            Map.entry(JPEG, List.of("jpg", "jpeg")),
            Map.entry(PNG, List.of("png")),
            Map.entry(WEBP, List.of("webp")),
            Map.entry(GIF, List.of("gif")),
            Map.entry(TIFF, List.of("tif", "tiff")),
            Map.entry(HEIC, List.of("heic")),
            Map.entry(HEIF, List.of("heif")),
            Map.entry(SVG, List.of("svg"))
    );
    /**
     * Types Tika recognises that the archive keeps without showing: working files of the people who made a spex
     * (design, layout, notation, spreadsheets, archives), accepted only with their own extensions and only downloaded.
     * What Tika cannot tell from unknown binary, PostScript and Outlook messages are left out on purpose.
     */
    private static final Map<String, Set<String>> KEPT = Map.ofEntries(
            Map.entry("application/x-sibelius", Set.of("sib")),
            Map.entry("application/vnd.makemusic.notation", Set.of("musx")),
            Map.entry("application/vnd.musician", Set.of("mus")),
            Map.entry("application/x-guitar-pro", Set.of("gp", "gp3", "gp4", "gp5", "gpx")),
            Map.entry("image/vnd.adobe.photoshop", Set.of("psd")),
            Map.entry("application/illustrator", Set.of("ai")),
            Map.entry("application/x-adobe-indesign", Set.of("indd")),
            Map.entry("application/vnd.adobe.indesign-idml-package", Set.of("idml")),
            Map.entry("application/coreldraw", Set.of("cdr")),
            Map.entry("image/vnd.dwg", Set.of("dwg")),
            Map.entry("image/bmp", Set.of("bmp")),
            Map.entry("audio/mpeg", Set.of("mp3")),
            Map.entry("text/csv", Set.of("csv")),
            Map.entry("application/vnd.ms-excel", Set.of("xls")),
            Map.entry("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", Set.of("xlsx")),
            Map.entry("application/vnd.openxmlformats-officedocument.presentationml.presentation", Set.of("pptx"))
    );
    /**
     * Generic containers, accepted only with these extensions.
     */
    private static final Map<String, Set<String>> CONTAINERS = Map.of(
            "application/zip", Set.of("zip", "mxl", "mscz", "dorico"),
            "application/xml", Set.of("musicxml", "xml", "mscx"),
            OCTET_STREAM, Set.of("sib", "mus", "musx", "dorico")
    );
    private static final Map<String, String> CANONICAL = Map.of(
            "application/x-tika-ooxml", DOCX,
            "application/x-tika-msoffice", DOC
    );
    private static final Set<String> TEXT_TYPES = Set.of(DOCX, DOC, ODT, RTF, TEXT, TEX, MUSICXML, "application/xml");
    private static final Set<String> IMAGE_TYPES = Set.of(JPEG, PNG, WEBP, GIF, TIFF, HEIC, HEIF, SVG);
    /**
     * SVG too: only one {@link SafeSvg} finds free of script and external references is ever taken, and it is served
     * with {@link SafeSvg#CONTENT_SECURITY_POLICY}, so that opened on its own it runs nothing and loads nothing.
     */
    private static final Set<String> INLINE_TYPES = Set.of(PDF, JPEG, PNG, WEBP, GIF, TIFF, HEIC, HEIF, SVG);
    /**
     * Binary formats a browser does not render, served with their own type.
     */
    private static final Set<String> OPAQUE_TYPES = Set.of(DOCX, DOC, ODT, MIDI, "application/zip");

    private final Tika tika = new Tika();
    /**
     * More extensions accepted for content Tika cannot tell from unknown binary or plain text, from configuration
     * ({@code archive.files.binary-extensions}, {@code archive.files.text-extensions}), so that a format found in old
     * material can be added without a release: NoteWorthy Composer, Guitar Pro, Capella by default.
     */
    private final Set<String> binaryExtensions;
    private final Set<String> textExtensions;

    @org.springframework.beans.factory.annotation.Autowired
    public FileTypes(@org.springframework.beans.factory.annotation.Value("${archive.files.binary-extensions:nwc,gp,gp3,gp4,gp5,gpx,cap,capx}") final List<String> binaryExtensions,
                     @org.springframework.beans.factory.annotation.Value("${archive.files.text-extensions:tex,ly,abc}") final List<String> textExtensions) {
        this.binaryExtensions = Set.copyOf(binaryExtensions.stream().map(String::strip).map(String::toLowerCase).toList());
        this.textExtensions = Set.copyOf(textExtensions.stream().map(String::strip).map(String::toLowerCase).toList());
    }

    public FileTypes() {
        this(List.of("nwc", "gp", "gp3", "gp4", "gp5", "gpx", "cap", "capx"), List.of("tex", "ly", "abc"));
    }

    public static String extensionOf(final String fileName) {
        final int dot = fileName.lastIndexOf('.');

        return dot < 0 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /**
     * Whether text can be extracted from files of this type with Tika (PDFs are read page by page with PDFBox).
     */
    public static boolean hasExtractableText(final String contentType) {
        return TEXT_TYPES.contains(contentType);
    }

    public static boolean isImage(final String contentType) {
        return IMAGE_TYPES.contains(contentType);
    }

    /**
     * Whether a file of this type may be shown in the browser: PDFs, for pdf.js, and images, SVG included (checked when
     * it was taken, and sandboxed when served). Every other type is only ever downloaded, since a browser could run what
     * is in it (an XHTML script in XML, say).
     */
    public static boolean isInline(final String contentType) {
        return INLINE_TYPES.contains(contentType);
    }

    /**
     * The type a file is served with: its own for PDFs, images and binary office and audio formats, and
     * {@code application/octet-stream} for XML, text, RTF and notation formats, which a browser might otherwise render.
     */
    public static String servedType(final String contentType) {
        return INLINE_TYPES.contains(contentType) || OPAQUE_TYPES.contains(contentType) ? contentType : OCTET_STREAM;
    }

    /**
     * Detects the type of a file by its content, with its name as a hint.
     *
     * @throws BadRequestException when the type is not accepted
     */
    public Detected detect(final Path file, final String name) throws IOException {
        final String detected;

        // A file-backed TikaInputStream lets Tika open zips as such instead of guessing from a stream
        try (InputStream in = TikaInputStream.get(file)) {
            detected = tika.detect(in, name);
        }

        final String extension = extensionOf(name);

        if (OCTET_STREAM.equals(detected) && binaryExtensions.contains(extension)) {
            return new Detected(detected, extension);
        }
        if (TEXT.equals(detected) && textExtensions.contains(extension)) {
            return new Detected(TEXT, extension);
        }

        final List<String> known = KNOWN.get(detected);

        if (SVG.equals(detected)) {
            requireSafeSvg(file, name);
        }
        if (known != null) {
            return new Detected(CANONICAL.getOrDefault(detected, detected), known.contains(extension) ? extension : known.getFirst());
        }

        // Tika's detection may carry parameters, as in "image/bmp; format=compressed"
        final String base = detected.contains(";") ? detected.substring(0, detected.indexOf(';')).strip() : detected;
        final Set<String> kept = KEPT.get(base);

        if (kept != null && kept.contains(extension)) {
            return new Detected(base, extension);
        }

        final Set<String> container = CONTAINERS.get(detected);

        if (container != null && container.contains(extension)) {
            return new Detected(detected, extension);
        }
        throw new BadRequestException("error.file.type", name, detected);
    }

    private static void requireSafeSvg(final Path file, final String name) throws IOException {
        if (Files.size(file) > MAX_SVG || !SafeSvg.isSafe(Files.readAllBytes(file))) {
            throw new BadRequestException("error.file.svg", name);
        }
    }

    /**
     * A file's accepted type and the extension it is stored with.
     */
    public record Detected(String contentType, String extension) {
    }
}
