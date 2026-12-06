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

package nu.fgv.archive.server.download;

import nu.fgv.archive.server.file.FileService.StoredFile;
import nu.fgv.archive.server.file.FileTypes;
import nu.fgv.archive.server.util.error.ResourceNotFoundException;
import nu.fgv.archive.server.util.image.SafeSvg;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * How files, previews and zips are answered, for users and share links alike. A file is answered with byte-range
 * support, so that pdf.js loads a large PDF page by page; Spring answers a {@code Range} request with
 * {@code 206 Partial Content}. Files are never sniffed or run by the browser: only PDFs and images are served inline,
 * every other type as an attachment, XML, text and notation formats as {@code application/octet-stream}, and all with a
 * sandboxing Content Security Policy; an SVG's ({@link SafeSvg#CONTENT_SECURITY_POLICY}) lets it keep its inline
 * styles. An SVG is its own preview.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
final class FileResponses {

    private static final CacheControl CACHE = CacheControl.maxAge(Duration.ofMinutes(10)).cachePrivate();
    private static final String NOSNIFF = "nosniff";
    private static final String SANDBOX = "sandbox; default-src 'none'";

    private FileResponses() {
    }

    static ResponseEntity<Resource> file(final StoredFile file, final boolean download) {
        if (!Files.isRegularFile(file.path())) {
            throw new ResourceNotFoundException("error.file.missing", file.uuid());
        }

        // Only PDFs and images are ever shown in the page; anything else is a download, typed so it cannot be rendered
        final boolean inline = !download && FileTypes.isInline(file.contentType());
        final ContentDisposition disposition = (inline ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(file.downloadName(), StandardCharsets.UTF_8).build();

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(FileTypes.servedType(file.contentType())))
                .cacheControl(CACHE)
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", NOSNIFF)
                .header("Content-Security-Policy", policy(file))
                .body(new FileSystemResource(file.path()));
    }

    /**
     * The first-page preview, a PNG; for an SVG the SVG itself, which every browser shows as it is.
     */
    static ResponseEntity<Resource> preview(final StoredFile file) {
        final boolean svg = FileTypes.SVG.equals(file.contentType());
        final Path preview = svg ? file.path() : file.preview();

        if (!file.hasPreview() || !Files.isRegularFile(preview)) {
            throw new ResourceNotFoundException("error.file.noPreview", file.uuid());
        }
        return ResponseEntity.ok()
                .contentType(svg ? MediaType.parseMediaType(FileTypes.SVG) : MediaType.IMAGE_PNG)
                .cacheControl(CACHE)
                .header("X-Content-Type-Options", NOSNIFF)
                .header("Content-Security-Policy", policy(file))
                .body(new FileSystemResource(preview));
    }

    private static String policy(final StoredFile file) {
        return FileTypes.SVG.equals(file.contentType()) ? SafeSvg.CONTENT_SECURITY_POLICY : SANDBOX;
    }

    /**
     * Streams a zip, stored rather than compressed: PDFs hardly shrink.
     */
    static ResponseEntity<StreamingResponseBody> zip(final DownloadService.ZipPlan plan) {
        final StreamingResponseBody body = out -> {
            try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
                zip.setLevel(0);
                for (final DownloadService.ZipItem item : plan.items()) {
                    if (Files.isRegularFile(item.file().path())) {
                        zip.putNextEntry(new ZipEntry(item.name()));
                        Files.copy(item.file().path(), zip);
                        zip.closeEntry();
                    }
                }
            }
        };

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/zip"))
                .header("X-Content-Type-Options", NOSNIFF)
                .header("Content-Security-Policy", SANDBOX)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(plan.name(), StandardCharsets.UTF_8).build().toString())
                .body(body);
    }
}
