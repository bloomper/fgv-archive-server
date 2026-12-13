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

package nu.fgv.archive.server;

import nu.fgv.archive.server.file.FileRole;
import nu.fgv.archive.server.util.data.SampleFiles;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The archive end to end: restricted files, share links, byte ranges, search, numbers, instruments and transpositions.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
class ArchiveIntegrationTest extends AbstractIntegrationTest {

    @TempDir
    private Path folder;

    private String manuscriptVersion(final boolean publish) {
        final String versionId = graphQl(EDITOR)
                .document("mutation($spex: ID!) { manuscriptCreate(input: {spexId: $spex}) { id versions { id restricted } } }")
                .variable("spex", SPEX_ID)
                .execute()
                .path("manuscriptCreate.versions[0].restricted").entity(Boolean.class).isEqualTo(false)
                .path("manuscriptCreate.versions[0].id").entity(String.class).get();

        if (publish) {
            publish(versionId);
        }
        return versionId;
    }

    private String arrangementVersion(final String spexId, final String title) {
        final String numberId = number(spexId, title);

        return graphQl(EDITOR)
                .document("mutation($number: ID!) { arrangementCreate(input: {numberId: $number}) { versions { id restricted } } }")
                .variable("number", numberId)
                .execute()
                .path("arrangementCreate.versions[0].restricted").entity(Boolean.class).isEqualTo(true)
                .path("arrangementCreate.versions[0].id").entity(String.class).get();
    }

    private void publish(final String versionId) {
        graphQl(EDITOR)
                .document("mutation($id: ID!) { versionPublish(id: $id, published: true) { published } }")
                .variable("id", versionId)
                .execute()
                .path("versionPublish.published").entity(Boolean.class).isEqualTo(true);
    }

    private Path pdf(final String name, final int pages) throws IOException {
        final Path file = folder.resolve(name);

        if (name.startsWith("Manus")) {
            SampleFiles.manuscript(file, "Cleopatra", "Original", pages);
        } else {
            SampleFiles.music(file, "Ouvertyr", name, pages, 1);
        }
        return file;
    }

    /**
     * Adds a file, with its role and instruments guessed from its name unless given.
     */
    private String addFile(final String versionId, final Path file, final @Nullable String roleId,
                           final @Nullable List<String> instrumentIds, final @Nullable String pitch) throws IOException {
        final Map<String, Object> input = new HashMap<>();

        input.put("versionId", versionId);
        input.put("uploadId", upload(EDITOR, file));
        if (roleId != null) {
            input.put("roleId", roleId);
            input.put("instrumentIds", instrumentIds);
        }
        if (pitch != null) {
            input.put("transposition", Map.of("pitch", pitch, "octave", 0));
        }
        return graphQl(EDITOR)
                .document("mutation($input: FileAddInput!) { fileAdd(input: $input) { id } }")
                .variable("input", input)
                .execute()
                .path("fileAdd.id").entity(String.class).get();
    }

    private ResponseEntity<byte[]> get(final String path, final @Nullable String user, final @Nullable String range) {
        return http().get()
                .uri(path)
                .headers(headers -> {
                    if (user != null) {
                        headers.set(HttpHeaders.AUTHORIZATION, token(user));
                    }
                    if (range != null) {
                        headers.set(HttpHeaders.RANGE, range);
                    }
                })
                .retrieve()
                .onStatus(_ -> true, (_, _) -> {
                })
                .toEntity(byte[].class);
    }

    private String shareLink(final Map<String, Object> input) {
        return graphQl(EDITOR)
                .document("mutation($input: ShareLinkInput!) { shareLinkCreate(input: $input) { token shareLink { id status } } }")
                .variable("input", input)
                .execute()
                .path("shareLinkCreate.shareLink.status").entity(String.class).isEqualTo("VALID")
                .path("shareLinkCreate.token").entity(String.class).get();
    }

    @Test
    void aUserCannotOpenARestrictedFileButAnEditorCan() throws IOException {
        final String versionId = arrangementVersion(SPEX_ID, "Ouvertyr");
        final String fileId = addFile(versionId, pdf("Trumpet 1.pdf", 1), null, null, null);

        publish(versionId);

        graphQl(VIEWER)
                .document("query($id: ID!) { file(id: $id) { title canOpen role { id } instruments { id } desk transposition { pitch } } }")
                .variable("id", fileId)
                .execute()
                .path("file.title").entity(String.class).isEqualTo("Trumpet 1")
                .path("file.canOpen").entity(Boolean.class).isEqualTo(false)
                .path("file.role.id").entity(String.class).isEqualTo(FileRole.PART.toString())
                .path("file.instruments[0].id").entity(String.class).isEqualTo(TRUMPET)
                .path("file.desk").entity(String.class).isEqualTo("1")
                .path("file.transposition.pitch").entity(String.class).isEqualTo("B_FLAT");

        assertThat(get("/api/files/" + fileId, VIEWER, null).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(get("/api/versions/" + versionId + "/parts/zip", VIEWER, null).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(get("/api/files/" + fileId, NO_ACCESS, null).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(get("/api/files/" + fileId, null, null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        final ResponseEntity<byte[]> editor = get("/api/files/" + fileId + "?download=true", EDITOR, null);

        assertThat(editor.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(new String(editor.getBody(), 0, 5)).isEqualTo("%PDF-");
        // Downloads of restricted files are logged with who
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM download_log WHERE user_subject IS NOT NULL").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void anOpenFileIsServedWithByteRanges() throws IOException {
        final String versionId = manuscriptVersion(false);
        final String fileId = addFile(versionId, pdf("Manus.pdf", 3), null, null, null);

        publish(versionId);

        final ResponseEntity<byte[]> range = get("/api/files/" + fileId, VIEWER, "bytes=0-99");

        assertThat(range.getStatusCode()).isEqualTo(HttpStatus.PARTIAL_CONTENT);
        assertThat(range.getBody()).hasSize(100);
        assertThat(range.getHeaders().getFirst(HttpHeaders.CONTENT_RANGE)).startsWith("bytes 0-99/");
    }

    @Test
    void anUnpublishedVersionIsHiddenFromUsers() throws IOException {
        final String versionId = manuscriptVersion(false);
        final String fileId = addFile(versionId, pdf("Manus.pdf", 2), null, null, null);

        graphQl(VIEWER).document("query($id: ID!) { version(id: $id) { id } }").variable("id", versionId).execute()
                .path("version").valueIsNull();
        assertThat(get("/api/files/" + fileId, VIEWER, null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void aShareLinkOpensExactlyItsFilesWithoutLoggingIn() throws IOException {
        final String versionId = arrangementVersion(SPEX_ID, "Ouvertyr");
        final String shared = addFile(versionId, pdf("Trumpet 1.pdf", 1), null, null, null);
        final String other = addFile(versionId, pdf("Trombon.pdf", 1), null, null, null);

        publish(versionId);

        final String token = shareLink(Map.of("name", "Ali Baba 2028, band", "fileIds", List.of(shared)));

        assertThat(get("/api/share/" + token + "/files/" + shared + "?download=true", null, null).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get("/api/share/" + token + "/files/" + other, null, null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(get("/api/share/not-a-token/files/" + shared, null, null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        graphQl(null)
                .document("query($token: String!) { sharedView(token: $token) { status name spex { id } instruments { id } transpositions versions { id files { id canOpen } } } }")
                .variable("token", token)
                .execute()
                .path("sharedView.status").entity(String.class).isEqualTo("VALID")
                .path("sharedView.spex").valueIsNull()
                .path("sharedView.instruments").entityList(Object.class).hasSize(0)
                .path("sharedView.versions[*].id").entityList(String.class).containsExactly(versionId)
                .path("sharedView.versions[0].files[*].id").entityList(String.class).containsExactly(shared)
                // A restricted file still opens through the link
                .path("sharedView.versions[0].files[0].canOpen").entity(Boolean.class).isEqualTo(true);
        // Downloads through a link are logged against the link, without a user
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM download_log WHERE share_link_id IS NOT NULL AND user_subject IS NULL")
                .query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void expiredAndRevokedLinksAreRefusedAndSayWhoMadeThem() throws IOException {
        final String versionId = manuscriptVersion(false);
        final String fileId = addFile(versionId, pdf("Manus.pdf", 2), null, null, null);

        publish(versionId);

        final String revoked = shareLink(Map.of("name", "Styrgruppen", "versionIds", List.of(versionId)));
        final String expired = shareLink(Map.of("name", "Orkestern", "versionIds", List.of(versionId)));
        final String linkId = graphQl(EDITOR).document("{ shareLinks { id name } }").execute()
                .path("shareLinks[?(@.name == 'Styrgruppen')].id").entityList(String.class).get().getFirst();

        graphQl(EDITOR).document("mutation($id: ID!) { shareLinkRevoke(id: $id) { status } }").variable("id", linkId).execute()
                .path("shareLinkRevoke.status").entity(String.class).isEqualTo("REVOKED");
        jdbcClient.sql("UPDATE share_link SET expires_at = '2020-01-01' WHERE name = 'Orkestern'").update();

        final ResponseEntity<byte[]> gone = get("/api/share/" + revoked + "/files/" + fileId, null, null);

        assertThat(gone.getStatusCode()).isEqualTo(HttpStatus.GONE);
        assertThat(new String(gone.getBody())).contains("SHARE_LINK_REVOKED").contains("Erik");
        assertThat(new String(get("/api/share/" + expired + "/files/" + fileId, null, null).getBody())).contains("SHARE_LINK_EXPIRED");
        graphQl(null)
                .document("query($token: String!) { sharedView(token: $token) { status createdByName versions { id } } }")
                .variable("token", expired)
                .execute()
                .path("sharedView.status").entity(String.class).isEqualTo("EXPIRED")
                .path("sharedView.createdByName").entity(String.class).isEqualTo("Erik Test")
                .path("sharedView.versions").entityList(Object.class).hasSize(0);
    }

    @Test
    void searchFindsTextInAPdfWithItsPage() throws IOException {
        final String versionId = manuscriptVersion(false);

        addFile(versionId, pdf("Manus.pdf", 3), null, null, null);
        publish(versionId);
        assertThat(fileProcessor.processPending()).isEqualTo(1);

        graphQl(VIEWER)
                .document("query($q: String!) { search(q: $q) { textHits { page snippet file { pages hasText hasPreview } } } }")
                .variable("q", SampleFiles.SEARCH_WORD)
                .execute()
                .path("search.textHits[0].page").entity(Integer.class).isEqualTo(2)
                .path("search.textHits[0].snippet").entity(String.class).satisfies(snippet -> assertThat(snippet).containsIgnoringCase(SampleFiles.SEARCH_WORD))
                .path("search.textHits[0].file.pages").entity(Integer.class).isEqualTo(3)
                .path("search.textHits[0].file.hasPreview").entity(Boolean.class).isEqualTo(true);
    }

    @Test
    void spexipediaGetsAnOpenDocumentWithSignedLinksToItsPreviewsOnly() throws IOException {
        final String versionId = manuscriptVersion(false);
        final String fileId = addFile(versionId, pdf("Manus.pdf", 2), null, null, null);
        final String query = "query($id: ID!) { spexipediaDocument(id: $id) { id kindNameSv files { id pages previewUrl } } }";

        assertThat(fileProcessor.processPending()).isEqualTo(1);

        final String manuscriptId = jdbcClient.sql("SELECT m.uuid FROM manuscript m JOIN material_version v ON v.manuscript_id = m.id WHERE v.uuid = :v")
                .param("v", versionId).query(String.class).single();
        final String service = serviceToken("fgv-spexipedia-service");

        // Not before it is published
        graphQlWithToken(service).document(query).variable("id", manuscriptId).execute().path("spexipediaDocument").valueIsNull();
        publish(versionId);

        final String previewUrl = graphQlWithToken(service).document(query).variable("id", manuscriptId).execute()
                .path("spexipediaDocument.files[0].id").entity(String.class).isEqualTo(fileId)
                .path("spexipediaDocument.files[0].pages").entity(Integer.class).isEqualTo(2)
                .path("spexipediaDocument.files[0].previewUrl").entity(String.class).get();
        final String path = previewUrl.substring(previewUrl.indexOf("/media/"));

        final ResponseEntity<byte[]> preview = get(path, null, null);

        assertThat(preview.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(preview.getHeaders().getContentType()).hasToString("image/png");
        // A link opens its own preview only, and no file
        assertThat(get(path.replace("preview", "x"), null, null).getStatusCode().is4xxClientError()).isTrue();
        assertThat(get(path.replace(fileId, UUID.randomUUID().toString()), null, null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        expectError(graphQl(EDITOR).document(query).variable("id", manuscriptId).execute(), "FORBIDDEN");
    }

    @Test
    void anAnimatedGifScanIsAcceptedServedAsAGifAndPreviewed() throws IOException {
        final String versionId = manuscriptVersion(false);
        final Path gif = folder.resolve("Sida 1.gif");
        final ImageWriter writer = ImageIO.getImageWritersByFormatName("gif").next();

        try (ImageOutputStream out = ImageIO.createImageOutputStream(gif.toFile())) {
            writer.setOutput(out);
            writer.prepareWriteSequence(null);
            writer.writeToSequence(new IIOImage(new BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB), null, null), null);
            writer.writeToSequence(new IIOImage(new BufferedImage(40, 30, BufferedImage.TYPE_INT_ARGB), null, null), null);
            writer.endWriteSequence();
        } finally {
            writer.dispose();
        }

        final String fileId = addFile(versionId, gif, null, null, null);

        assertThat(fileProcessor.processPending()).isEqualTo(1);
        graphQl(EDITOR)
                .document("query($id: ID!) { file(id: $id) { contentType hasPreview role { id } } }")
                .variable("id", fileId)
                .execute()
                .path("file.contentType").entity(String.class).isEqualTo("image/gif")
                .path("file.hasPreview").entity(Boolean.class).isEqualTo(true)
                .path("file.role.id").entity(String.class).isEqualTo(FileRole.SCAN.toString());

        final ResponseEntity<byte[]> file = get("/api/files/" + fileId, EDITOR, null);

        assertThat(file.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(file.getHeaders().getContentType()).hasToString("image/gif");
        assertThat(file.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION)).startsWith("inline");

        final ResponseEntity<byte[]> preview = get("/api/files/" + fileId + "/preview", EDITOR, null);

        assertThat(preview.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(preview.getHeaders().getContentType()).hasToString("image/png");
    }

    @Test
    void aHeicScanIsServedInlineWithAPreviewAndAnSvgInlineAsItsOwnPreview() throws IOException {
        final String versionId = manuscriptVersion(false);
        final Path heic = folder.resolve("Sida 2.heic");
        final Path svg = Files.writeString(folder.resolve("Logga.svg"),
                "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 4 3\"><rect width=\"4\" height=\"3\"/></svg>");

        try (java.io.InputStream in = java.util.Objects.requireNonNull(getClass().getResourceAsStream("/image.heic"))) {
            Files.write(heic, in.readAllBytes());
        }

        final String heicId = addFile(versionId, heic, null, null, null);
        final String svgId = addFile(versionId, svg, null, null, null);

        assertThat(fileProcessor.processPending()).isEqualTo(2);
        graphQl(EDITOR)
                .document("query($id: ID!) { file(id: $id) { contentType hasPreview processing } }")
                .variable("id", heicId)
                .execute()
                .path("file.contentType").entity(String.class).isEqualTo("image/heic")
                .path("file.processing").entity(String.class).isEqualTo("DONE")
                .path("file.hasPreview").entity(Boolean.class).isEqualTo(nu.fgv.archive.server.util.image.ImageConversionTest.installed("heif-convert"));
        graphQl(EDITOR)
                .document("query($id: ID!) { file(id: $id) { contentType hasPreview processing } }")
                .variable("id", svgId)
                .execute()
                .path("file.contentType").entity(String.class).isEqualTo("image/svg+xml")
                .path("file.processing").entity(String.class).isEqualTo("DONE")
                .path("file.hasPreview").entity(Boolean.class).isEqualTo(true);

        assertThat(get("/api/files/" + heicId, EDITOR, null).getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION)).startsWith("inline");

        final ResponseEntity<byte[]> file = get("/api/files/" + svgId, EDITOR, null);

        assertThat(file.getHeaders().getContentType()).hasToString("image/svg+xml");
        assertThat(file.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION)).startsWith("inline");
        assertThat(file.getHeaders().getFirst("Content-Security-Policy")).isEqualTo("default-src 'none'; style-src 'unsafe-inline'; sandbox");

        final ResponseEntity<byte[]> preview = get("/api/files/" + svgId + "/preview", EDITOR, null);

        assertThat(preview.getHeaders().getContentType()).hasToString("image/svg+xml");
        assertThat(preview.getBody()).isEqualTo(Files.readAllBytes(svg));
    }

    @Test
    void anSvgWithAScriptIsRejected() throws IOException {
        final String versionId = manuscriptVersion(false);
        final Path svg = Files.writeString(folder.resolve("Logga.svg"),
                "<svg xmlns=\"http://www.w3.org/2000/svg\" onload=\"alert(1)\"><rect/></svg>");

        expectError(graphQl(EDITOR)
                .document("mutation($input: FileAddInput!) { fileAdd(input: $input) { id } }")
                .variable("input", Map.of("versionId", versionId, "uploadId", upload(EDITOR, svg)))
                .execute(), "BAD_REQUEST");
    }

    @Test
    void aFileOfARefusedTypeIsRejected() throws IOException {
        final String versionId = manuscriptVersion(false);
        final Path program = Files.write(folder.resolve("Partitur.pdf"), SampleFiles.disallowed());

        expectError(graphQl(EDITOR)
                .document("mutation($input: FileAddInput!) { fileAdd(input: $input) { id } }")
                .variable("input", Map.of("versionId", versionId, "uploadId", upload(EDITOR, program)))
                .execute(), "BAD_REQUEST");
    }

    @Test
    void aPartWithTwoInstrumentsMatchesAFilterOnEither() throws IOException {
        final String versionId = arrangementVersion(SPEX_ID, "Ouvertyr");
        final String shared = addFile(versionId, pdf("Trumpet & Trombone.pdf", 1), null, null, null);

        addFile(versionId, pdf("Altsax.pdf", 1), null, null, null);
        publish(versionId);

        for (final String instrument : List.of(TRUMPET, TROMBONE)) {
            graphQl(EDITOR)
                    .document("query($id: ID!, $instrument: ID!) { version(id: $id) { files(parts: {instrumentIds: [$instrument]}) { id instruments { id } } } }")
                    .variable("id", versionId)
                    .variable("instrument", instrument)
                    .execute()
                    .path("version.files[*].id").entityList(String.class).containsExactly(shared)
                    .path("version.files[0].instruments[*].id").entityList(String.class).containsExactly(TRUMPET, TROMBONE);
        }
        graphQl(EDITOR)
                .document("query($spex: ID!) { spex(id: $spex) { arrangements(parts: {instrumentIds: [\"" + ALTO_SAX + "\"]}) { id } } }")
                .variable("spex", SPEX_ID)
                .execute()
                .path("spex.arrangements").entityList(Object.class).hasSize(1);
    }

    @Test
    void partsAreFilteredByTransposition() throws IOException {
        final String versionId = arrangementVersion(SPEX_ID, "Ouvertyr");
        final String flat = addFile(versionId, pdf("Trumpet in Bb.pdf", 1), null, null, null);
        final String concert = addFile(versionId, pdf("Trumpet i C.pdf", 1), FileRole.PART.toString(), List.of(TRUMPET), "C");

        publish(versionId);

        graphQl(EDITOR)
                .document("query($id: ID!) { version(id: $id) { bb: files(parts: {transpositions: [B_FLAT]}) { id } c: files(parts: {transpositions: [C], instrumentIds: [\"" + TRUMPET + "\"]}) { id } } }")
                .variable("id", versionId)
                .execute()
                .path("version.bb[*].id").entityList(String.class).containsExactly(flat)
                .path("version.c[*].id").entityList(String.class).containsExactly(concert);

        final ResponseEntity<byte[]> zip = get("/api/spex/" + SPEX_ID + "/parts/zip?transpositions=B_FLAT", EDITOR, null);

        assertThat(zip.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(zip.getHeaders().getContentType()).hasToString("application/zip");
    }

    @Test
    void anInstrumentShareLinkOpensPartsAddedAfterItWasMade() throws IOException {
        final String versionId = arrangementVersion(SPEX_ID, "Ouvertyr");

        addFile(versionId, pdf("Trumpet 1.pdf", 1), null, null, null);
        addFile(versionId, pdf("Trombon.pdf", 1), null, null, null);
        publish(versionId);

        final String token = shareLink(Map.of("name", "Ali Baba 2028, brass", "spexId", SPEX_ID, "instrumentIds", List.of(TRUMPET)));
        final String later = addFile(versionId, pdf("Trumpet 2.pdf", 1), null, null, null);

        graphQl(null)
                .document("query($token: String!) { sharedView(token: $token) { spex { id } instruments { id } transpositions versions { files { id title canOpen } } } }")
                .variable("token", token)
                .execute()
                .path("sharedView.spex.id").entity(String.class).isEqualTo(SPEX_ID)
                .path("sharedView.instruments[*].id").entityList(String.class).containsExactly(TRUMPET)
                .path("sharedView.transpositions").entityList(String.class).hasSize(0)
                .path("sharedView.versions[0].files[*].title").entityList(String.class).containsExactly("Trumpet 1", "Trumpet 2")
                .path("sharedView.versions[0].files[*].canOpen").entityList(Boolean.class).containsExactly(true, true);
        assertThat(get("/api/share/" + token + "/files/" + later, null, null).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get("/api/share/" + token + "/parts/zip", null, null).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void versionsAreFilteredByConcertKeyWhateverTheSpelling() {
        final String versionId = arrangementVersion(SPEX_ID, "Ouvertyr");

        graphQl(EDITOR)
                .document("mutation($id: ID!) { versionUpdate(id: $id, input: {label: \"Original\", key: {tonic: C_SHARP, mode: MAJOR}, modulations: [{tonic: D, mode: MAJOR}]}) { key { tonic mode } modulations { tonic } } }")
                .variable("id", versionId)
                .execute()
                .path("versionUpdate.key.tonic").entity(String.class).isEqualTo("C_SHARP")
                .path("versionUpdate.modulations[0].tonic").entity(String.class).isEqualTo("D");
        publish(versionId);
        graphQl(VIEWER)
                .document("{ search(q: \"\", key: {tonic: D_FLAT, mode: MAJOR}) { versions { id } } }")
                .execute()
                .path("search.versions[*].id").entityList(String.class).containsExactly(versionId);
        graphQl(VIEWER)
                .document("{ search(q: \"\", key: {tonic: D_FLAT, mode: MINOR}) { versions { id } } }")
                .execute()
                .path("search.versions").entityList(Object.class).hasSize(0);
    }

    @Test
    void sharedFilesAreNarrowedToPartsLikeAVersionsFiles() throws IOException {
        final String versionId = arrangementVersion(SPEX_ID, "Ouvertyr");
        final String trumpet = addFile(versionId, pdf("Trumpet 1.pdf", 1), null, null, null);

        addFile(versionId, pdf("Trombon.pdf", 1), null, null, null);
        addFile(versionId, pdf("Partitur.pdf", 1), FileRole.SCORE.toString(), List.of(), null);
        publish(versionId);

        final String token = shareLink(Map.of("name", "Ali Baba 2028, band", "versionIds", List.of(versionId)));

        graphQl(null)
                .document("query($token: String!) { sharedView(token: $token) { versions { all: files { id } trumpet: files(parts: {instrumentIds: [\"" + TRUMPET + "\"]}) { id } flat: files(parts: {transpositions: [B_FLAT]}) { id } } } }")
                .variable("token", token)
                .execute()
                .path("sharedView.versions[0].all").entityList(Object.class).hasSize(3)
                .path("sharedView.versions[0].trumpet[*].id").entityList(String.class).containsExactly(trumpet)
                .path("sharedView.versions[0].flat[*].id").entityList(String.class).containsExactly(trumpet);
    }

    @Test
    void anArrangementsPartsVersionFollowsTheZipsRule() throws IOException {
        final String original = arrangementVersion(SPEX_ID, "Ouvertyr");
        final String arrangementId = graphQl(EDITOR).document("query($id: ID!) { version(id: $id) { parentId } }")
                .variable("id", original).execute().path("version.parentId").entity(String.class).get();
        final String revival = graphQl(EDITOR)
                .document("mutation($parent: ID!, $spex: ID!) { versionCreate(parentId: $parent, input: {label: \"Nyuppsättning\", usedInSpexId: $spex}) { id } }")
                .variable("parent", arrangementId)
                .variable("spex", REVIVAL_ID)
                .execute()
                .path("versionCreate.id").entity(String.class).get();

        addFile(original, pdf("Trumpet 1.pdf", 1), null, null, null);
        addFile(revival, pdf("Trumpet 1.pdf", 1), null, null, null);
        publish(original);
        publish(revival);
        graphQl(EDITOR).document("mutation($id: ID!) { versionRecommend(id: $id, recommended: true) { id } }").variable("id", original).execute();

        final String query = "query($id: ID!, $spex: ID!) { arrangement(id: $id) { partsVersion(usedIn: $spex) { id } } }";

        // Used in the spex wins over recommended; else the recommended one
        graphQl(EDITOR).document(query).variable("id", arrangementId).variable("spex", REVIVAL_ID).execute()
                .path("arrangement.partsVersion.id").entity(String.class).isEqualTo(revival);
        graphQl(EDITOR).document(query).variable("id", arrangementId).variable("spex", SPEX_ID).execute()
                .path("arrangement.partsVersion.id").entity(String.class).isEqualTo(original);
        // Arrangement versions start restricted, so a user may open none of them
        graphQl(VIEWER).document(query).variable("id", arrangementId).variable("spex", SPEX_ID).execute()
                .path("arrangement.partsVersion").valueIsNull();
    }

    @Test
    void anEditorMarksAnAccessRequestHandled() throws IOException {
        final String versionId = arrangementVersion(SPEX_ID, "Ouvertyr");
        final String fileId = addFile(versionId, pdf("Trumpet 1.pdf", 1), null, null, null);

        publish(versionId);
        graphQl(VIEWER)
                .document("mutation($file: ID!) { accessRequestCreate(input: {fileIds: [$file], reason: \"Vi sätter upp spexet\"}) }")
                .variable("file", fileId)
                .execute();

        final String requestId = graphQl(EDITOR).document("{ accessRequests(handled: false) { id handledAt } }").execute()
                .path("accessRequests[0].handledAt").valueIsNull()
                .path("accessRequests[0].id").entity(String.class).get();

        graphQl(EDITOR).document("mutation($id: ID!) { accessRequestHandle(id: $id) { handledAt handledByName } }")
                .variable("id", requestId)
                .execute()
                .path("accessRequestHandle.handledAt").hasValue()
                .path("accessRequestHandle.handledByName").entity(String.class).isEqualTo("Erik Test");
        graphQl(EDITOR).document("{ open: accessRequests(handled: false) { id } done: accessRequests(handled: true) { id } all: accessRequests { id } }")
                .execute()
                .path("open").entityList(Object.class).hasSize(0)
                .path("done[*].id").entityList(String.class).containsExactly(requestId)
                .path("all[*].id").entityList(String.class).containsExactly(requestId);
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM audit_entry WHERE entity_type = 'ACCESS_REQUEST'").query(Long.class).single()).isEqualTo(1);
        expectError(graphQl(VIEWER).document("mutation($id: ID!) { accessRequestHandle(id: $id) { id } }").variable("id", requestId).execute(),
                "FORBIDDEN");
    }

    @Test
    void anEditorRenamesTheirShareLink() throws IOException {
        final String versionId = manuscriptVersion(true);

        shareLink(Map.of("name", "Styrgruppen", "versionIds", List.of(versionId)));

        final String linkId = graphQl(EDITOR).document("{ shareLinks { id } }").execute()
                .path("shareLinks[0].id").entity(String.class).get();

        graphQl(EDITOR).document("mutation($id: ID!) { shareLinkRename(id: $id, name: \" Ali Baba 2028, styrgruppen \") { name } }")
                .variable("id", linkId)
                .execute()
                .path("shareLinkRename.name").entity(String.class).isEqualTo("Ali Baba 2028, styrgruppen");
        expectError(graphQl(EDITOR).document("mutation($id: ID!) { shareLinkRename(id: $id, name: \" \") { name } }")
                .variable("id", linkId).execute(), "BAD_REQUEST");
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM audit_entry WHERE entity_type = 'SHARE_LINK' AND summary LIKE '%audit.shareLink.rename%'")
                .query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void scoresAndSourcesWithInstrumentsAreNotParts() throws IOException {
        final String versionId = arrangementVersion(SPEX_ID, "Ouvertyr");
        final String part = addFile(versionId, pdf("Trumpet 1.pdf", 1), null, null, null);

        addFile(versionId, pdf("Partitur.pdf", 1), FileRole.SCORE.toString(), List.of(TRUMPET), "B_FLAT");
        publish(versionId);

        final String token = shareLink(Map.of("name", "Trumpeterna", "spexId", SPEX_ID, "instrumentIds", List.of(TRUMPET)));

        graphQl(null).document("query($token: String!) { sharedView(token: $token) { versions { files { id } } } }")
                .variable("token", token).execute()
                .path("sharedView.versions[0].files[*].id").entityList(String.class).containsExactly(part);
        graphQl(EDITOR).document("query($id: ID!) { version(id: $id) { files(parts: {instrumentIds: [\"" + TRUMPET + "\"]}) { id } } }")
                .variable("id", versionId).execute()
                .path("version.files[*].id").entityList(String.class).containsExactly(part);
    }

    @Test
    void anInstrumentInAShareLinkIsMergedNotDeleted() throws IOException {
        final String versionId = arrangementVersion(SPEX_ID, "Ouvertyr");

        addFile(versionId, pdf("Trumpet 1.pdf", 1), null, null, null);
        publish(versionId);

        final String clarinet = graphQl(ADMIN).document("mutation { instrumentCreate(input: {nameSv: \"Klarinett\", nameEn: \"Clarinet\", group: WOODWIND}) { id } }")
                .execute().path("instrumentCreate.id").entity(String.class).get();
        final String token = shareLink(Map.of("name", "Blåset", "spexId", SPEX_ID, "instrumentIds", List.of(clarinet, TRUMPET)));

        graphQl(ADMIN).document("{ instruments { id useCount } }").execute()
                .path("instruments[?(@.id == '" + clarinet + "')].useCount").entityList(Integer.class).containsExactly(1);
        expectError(graphQl(ADMIN).document("mutation($id: ID!) { instrumentDelete(id: $id) }").variable("id", clarinet).execute(), "CONFLICT");
        graphQl(ADMIN).document("mutation($id: ID!, $into: ID!) { instrumentMerge(id: $id, intoId: $into) { id } }")
                .variable("id", clarinet).variable("into", TRUMPET).execute().path("instrumentMerge.id").entity(String.class).isEqualTo(TRUMPET);
        graphQl(null).document("query($token: String!) { sharedView(token: $token) { instruments { id } } }")
                .variable("token", token).execute()
                .path("sharedView.instruments[*].id").entityList(String.class).containsExactly(TRUMPET);
    }

    @Test
    void archiveWideCountsAreForAdminsOnly() {
        graphQl(ADMIN).document("{ fileRoles { fileCount } instruments { useCount } }").execute()
                .path("fileRoles[0].fileCount").entity(Integer.class).isEqualTo(0)
                .path("instruments[0].useCount").entity(Integer.class).isEqualTo(0);
        graphQl(EDITOR).document("{ fileRoles { fileCount } instruments { useCount } }").execute()
                .path("fileRoles[0].fileCount").valueIsNull()
                .path("instruments[0].useCount").valueIsNull();
    }

    @Test
    void anInstrumentsPartCountIsOfThePartsTheCallerSees() throws IOException {
        final String published = arrangementVersion(SPEX_ID, "Ouvertyr");

        addFile(published, pdf("Trumpet 1.pdf", 1), null, null, null);
        addFile(published, pdf("Partitur.pdf", 1), FileRole.SCORE.toString(), List.of(TRUMPET), null);
        publish(published);
        addFile(arrangementVersion(SPEX_ID, "Finalen"), pdf("Trumpet 2.pdf", 1), null, null, null);

        final String trumpet = "instruments[?(@.id == '" + TRUMPET + "')].partCount";

        // The score is no part, and the unpublished version's part is the editors' only
        graphQl(VIEWER).document("{ instruments { id partCount } }").execute()
                .path(trumpet).entityList(Integer.class).containsExactly(1)
                .path("instruments[?(@.id != '" + TRUMPET + "')].partCount").entityList(Integer.class)
                .satisfies(counts -> assertThat(counts).isNotEmpty().containsOnly(0));
        graphQl(EDITOR).document("{ instruments { id partCount } }").execute()
                .path(trumpet).entityList(Integer.class).containsExactly(2);

        final String token = shareLink(Map.of("name", "Trumpeterna", "spexId", SPEX_ID, "instrumentIds", List.of(TRUMPET)));

        graphQl(null).document("query($token: String!) { sharedView(token: $token) { instruments { partCount } } }")
                .variable("token", token).execute()
                .path("sharedView.instruments[0].partCount").valueIsNull();
    }

    @Test
    void searchMatchesOnlyArrangersOfVersionsTheCallerSees() {
        final String published = arrangementVersion(SPEX_ID, "Ouvertyr");
        final String arrangementId = graphQl(EDITOR).document("query($id: ID!) { version(id: $id) { parentId } }")
                .variable("id", published).execute().path("version.parentId").entity(String.class).get();

        publish(published);
        graphQl(EDITOR)
                .document("mutation($parent: ID!) { versionCreate(parentId: $parent, input: {label: \"Utkast\", arranger: \"Hemliga Hanna\"}) { id } }")
                .variable("parent", arrangementId).execute();

        graphQl(VIEWER).document("{ search(q: \"Hemliga\") { arrangements { id } } }").execute()
                .path("search.arrangements").entityList(Object.class).hasSize(0);
        graphQl(EDITOR).document("{ search(q: \"Hemliga\") { arrangements { id } } }").execute()
                .path("search.arrangements[*].id").entityList(String.class).containsExactly(arrangementId);
    }

    @Test
    void replacedContentTakesItsPlaceOnlyAfterTheCommit() throws IOException {
        final String versionId = manuscriptVersion(false);
        final String fileId = addFile(versionId, pdf("Manus.pdf", 2), null, null, null);
        final Path stored;

        try (var files = Files.walk(STORAGE.resolve("files"))) {
            stored = files.filter(Files::isRegularFile).findFirst().orElseThrow();
        }

        final byte[] before = Files.readAllBytes(stored);

        graphQl(EDITOR).document("mutation($id: ID!, $upload: String!) { fileReplace(id: $id, uploadId: $upload) { id } }")
                .variable("id", fileId).variable("upload", upload(EDITOR, pdf("Manus.pdf", 4))).execute()
                .path("fileReplace.id").entity(String.class).isEqualTo(fileId);

        try (var files = Files.walk(STORAGE.resolve("files"))) {
            assertThat(files.filter(Files::isRegularFile).toList()).containsExactly(stored);
        }
        assertThat(Files.readAllBytes(stored)).isNotEqualTo(before);
    }

    @Test
    void readingAFileIsLoggedWithoutTheClientSayingDownload() throws IOException {
        final String versionId = arrangementVersion(SPEX_ID, "Ouvertyr");
        final String fileId = addFile(versionId, pdf("Trumpet 1.pdf", 3), null, null, null);

        publish(versionId);
        // An editor reads a restricted part in the reader: the first range is a download, the rest are not, and reading
        // it again within minutes is the same download
        assertThat(get("/api/files/" + fileId, EDITOR, "bytes=0-99").getStatusCode()).isEqualTo(HttpStatus.PARTIAL_CONTENT);
        assertThat(get("/api/files/" + fileId, EDITOR, "bytes=100-199").getStatusCode()).isEqualTo(HttpStatus.PARTIAL_CONTENT);
        assertThat(get("/api/files/" + fileId, EDITOR, null).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM download_log").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void aKindIsNamedInTheLanguageOfTheRequestWithOtherLast() {
        graphQl(EDITOR).mutate().header(HttpHeaders.ACCEPT_LANGUAGE, "sv").build()
                .document("{ documentKinds { name } }").execute()
                .path("documentKinds[0].name").entity(String.class).isEqualTo("Manus")
                .path("documentKinds[-1].name").entity(String.class).isEqualTo("Övrigt");
        graphQl(EDITOR).document("{ documentKinds { name } }").execute()
                .path("documentKinds[0].name").entity(String.class).isEqualTo("Manuscript")
                .path("documentKinds[-1].name").entity(String.class).isEqualTo("Other");
    }

    @Test
    void aDocumentOfNoSpexIsListedUnderItsKindAndCanBeFiledUnderASpexLater() {
        final String kind = graphQl(EDITOR).document("{ documentKinds { id nameSv } }").execute()
                .path("documentKinds[?(@.nameSv == 'Spexbok')].id").entityList(String.class).get().getFirst();
        final String document = graphQl(EDITOR)
                .document("mutation($kind: ID!) { manuscriptCreate(input: {kindId: $kind}) { id title spexId versions { id usedInSpexId } } }")
                .variable("kind", kind)
                .execute()
                .path("manuscriptCreate.title").entity(String.class).isEqualTo("Spexbok")
                .path("manuscriptCreate.spexId").valueIsNull()
                .path("manuscriptCreate.versions[0].usedInSpexId").valueIsNull()
                .path("manuscriptCreate.id").entity(String.class).get();

        graphQl(EDITOR).document("query($kind: ID!) { documents(kindId: $kind) { id spex { id } } }").variable("kind", kind).execute()
                .path("documents[*].id").entityList(String.class).containsExactly(document);
        graphQl(EDITOR).document("{ documents { id } }").execute()
                .path("documents[*].id").entityList(String.class).containsExactly(document);
        // A user sees it only once a version is published
        graphQl(VIEWER).document("query($kind: ID!) { documents(kindId: $kind) { id } }").variable("kind", kind).execute()
                .path("documents").entityList(Object.class).hasSize(0);
        graphQl(EDITOR).document("{ documentKinds { nameSv documentCount } }").execute()
                .path("documentKinds[?(@.nameSv == 'Spexbok')].documentCount").entityList(Integer.class).containsExactly(1);

        graphQl(EDITOR).document("mutation($id: ID!, $spex: ID!) { manuscriptUpdate(id: $id, input: {spexId: $spex}) { spexId versions { usedInSpexId } } }")
                .variable("id", document).variable("spex", SPEX_ID).execute()
                .path("manuscriptUpdate.spexId").entity(String.class).isEqualTo(SPEX_ID)
                .path("manuscriptUpdate.versions[0].usedInSpexId").entity(String.class).isEqualTo(SPEX_ID);
        graphQl(EDITOR).document("query($kind: ID!) { documents(kindId: $kind, withoutSpex: true) { id } }").variable("kind", kind).execute()
                .path("documents").entityList(Object.class).hasSize(0);
    }

    @Test
    void usersCannotEdit() {
        expectError(graphQl(VIEWER)
                .document("mutation($spex: ID!) { manuscriptCreate(input: {spexId: $spex}) { id } }")
                .variable("spex", SPEX_ID)
                .execute(), "FORBIDDEN");
        expectError(graphQl(NO_ACCESS).document("{ spexList { id } }").execute(), "FORBIDDEN");
    }

    @Test
    void aDocumentCanBelongToARevival() {
        graphQl(EDITOR).document("mutation($spex: ID!) { manuscriptCreate(input: {spexId: $spex}) { spexId } }")
                .variable("spex", REVIVAL_ID).execute()
                .path("manuscriptCreate.spexId").entity(String.class).isEqualTo(REVIVAL_ID);
    }

    @Test
    void spexifyReadsOpenArrangementVersionsAndTheirFilesOnly() throws IOException {
        final String spexify = serviceToken("fgv-spexify-service");
        final String versionId = arrangementVersion(SPEX_ID, "Sheet music for Spexify");
        final String fileId = addFile(versionId, pdf("Partitur.pdf", 1), null, null, null);
        final String numberId = graphQl(EDITOR).document("query($id: ID!) { version(id: $id) { arrangement { numberId } } }")
                .variable("id", versionId).execute()
                .path("version.arrangement.numberId").entity(String.class).get();
        final String query = """
                query($numbers: [ID!]!) { spexifySheetMusic(numberIds: $numbers) {
                    numberId versions { id label files { id extension roleEn } } } }""";

        // Published but restricted: not for Spexify
        publish(versionId);
        graphQlWithToken(spexify).document(query).variable("numbers", List.of(numberId)).execute()
                .path("spexifySheetMusic").entityList(Object.class).hasSize(0);
        assertThat(getWithToken("/api/files/" + fileId, spexify).getStatusCode().value()).isEqualTo(404);

        graphQl(EDITOR).document("mutation($id: ID!) { versionUpdate(id: $id, input: {label: \"Original\", restricted: false}) { restricted } }")
                .variable("id", versionId).execute()
                .path("versionUpdate.restricted").entity(Boolean.class).isEqualTo(false);
        graphQlWithToken(spexify).document(query).variable("numbers", List.of(numberId)).execute()
                .path("spexifySheetMusic[0].numberId").entity(String.class).isEqualTo(numberId)
                .path("spexifySheetMusic[0].versions[0].id").entity(String.class).isEqualTo(versionId)
                .path("spexifySheetMusic[0].versions[0].files[0].id").entity(String.class).isEqualTo(fileId)
                .path("spexifySheetMusic[0].versions[0].files[0].extension").entity(String.class).isEqualTo("pdf");
        assertThat(getWithToken("/api/files/" + fileId, spexify).getStatusCode().value()).isEqualTo(200);

        // A manuscript's files stay closed to it, and the query to everyone else
        final String manuscriptFile = addFile(manuscriptVersion(true), pdf("Manus.pdf", 1), null, null, null);

        assertThat(getWithToken("/api/files/" + manuscriptFile, spexify).getStatusCode().value()).isEqualTo(404);
        expectError(graphQl(EDITOR).document(query).variable("numbers", List.of(numberId)).execute(), "FORBIDDEN");
    }

    private ResponseEntity<byte[]> getWithToken(final String path, final String token) {
        return http().get()
                .uri(path)
                .header(HttpHeaders.AUTHORIZATION, token)
                .retrieve()
                .onStatus(_ -> true, (_, _) -> {
                })
                .toEntity(byte[].class);
    }
}
