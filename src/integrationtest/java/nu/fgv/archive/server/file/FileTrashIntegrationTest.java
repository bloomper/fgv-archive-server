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

import nu.fgv.archive.server.AbstractIntegrationTest;
import nu.fgv.archive.server.util.data.SampleFiles;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.graphql.test.tester.GraphQlTester;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Single files in the trash: hidden wherever files are listed, served, zipped, searched, shared and counted, restored to
 * their place by editors, and deleted for good by admins only.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
class FileTrashIntegrationTest extends AbstractIntegrationTest {

    @TempDir
    private Path folder;

    private String numberId;
    private String arrangementId;
    private String versionId;
    private String first;
    private String second;
    private String third;

    /**
     * An open arrangement version with three trumpet parts, read by the worker.
     */
    @BeforeEach
    void anArrangementWithThreeParts() throws IOException {
        numberId = number(SPEX_ID, "Ouvertyr");

        final GraphQlTester.Response created = graphQl(EDITOR)
                .document("mutation($number: ID!) { arrangementCreate(input: {numberId: $number}) { id versions { id } } }")
                .variable("number", numberId).execute();

        arrangementId = created.path("arrangementCreate.id").entity(String.class).get();
        versionId = created.path("arrangementCreate.versions[0].id").entity(String.class).get();
        first = addPart("Trumpet 1");
        second = addPart("Trumpet 2");
        third = addPart("Trumpet 3");
        run(EDITOR, "mutation($id: ID!) { versionUpdate(id: $id, input: {label: \"Original\", restricted: false}) { id } }", versionId);
        run(EDITOR, "mutation($id: ID!) { versionPublish(id: $id, published: true) { id } }", versionId);
        assertThat(fileProcessor.processPending()).isEqualTo(3);
    }

    private String addPart(final String name) throws IOException {
        final Path pdf = folder.resolve(name + ".pdf");

        SampleFiles.music(pdf, "Ouvertyr", name, 1, 1);
        return graphQl(EDITOR)
                .document("mutation($input: FileAddInput!) { fileAdd(input: $input) { id } }")
                .variable("input", Map.of("versionId", versionId, "uploadId", upload(EDITOR, pdf)))
                .execute().path("fileAdd.id").entity(String.class).get();
    }

    private GraphQlTester.Response run(final String user, final String document, final String id) {
        return graphQl(user).document(document).variable("id", id).execute();
    }

    private void trash(final String fileId) {
        run(EDITOR, "mutation($id: ID!) { fileTrash(id: $id) { id canOpen } }", fileId)
                .path("fileTrash.canOpen").entity(Boolean.class).isEqualTo(false);
    }

    private List<String> filesOf(final String user) {
        return run(user, "query($id: ID!) { version(id: $id) { files { id } } }", versionId)
                .path("version.files[*].id").entityList(String.class).get();
    }

    private ResponseEntity<byte[]> get(final String path, final @Nullable String user) {
        return http().get().uri(path)
                .headers(headers -> {
                    if (user != null) {
                        headers.set(HttpHeaders.AUTHORIZATION, token(user));
                    }
                })
                .retrieve()
                .onStatus(_ -> true, (_, _) -> {
                })
                .toEntity(byte[].class);
    }

    private static List<String> namesIn(final byte[] zip) throws IOException {
        final List<String> names = new ArrayList<>();

        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (var entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                names.add(entry.getName());
            }
        }
        return names;
    }

    private String shareLink(final Map<String, Object> input) {
        return graphQl(EDITOR).document("mutation($input: ShareLinkInput!) { shareLinkCreate(input: $input) { token } }")
                .variable("input", input).execute().path("shareLinkCreate.token").entity(String.class).get();
    }

    private List<Path> stored(final String fileId) throws IOException {
        try (var files = Files.walk(STORAGE)) {
            return files.filter(path -> path.getFileName().toString().startsWith(fileId)).toList();
        }
    }

    @Test
    void aTrashedFileIsHiddenEverywhereAndComesBackToItsPlace() throws IOException {
        trash(second);

        // Its content stays, but nobody reaches it, editors neither
        assertThat(stored(second)).hasSize(2);
        for (final String user : List.of(VIEWER, EDITOR, ADMIN)) {
            assertThat(filesOf(user)).containsExactly(first, third);
            run(user, "query($id: ID!) { file(id: $id) { id } }", second).path("file").valueIsNull();
            assertThat(get("/api/files/" + second, user).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(get("/api/files/" + second + "/preview", user).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        }
        assertThat(namesIn(get("/api/versions/" + versionId + "/zip", VIEWER).getBody())).containsExactly("Trumpet 1.pdf", "Trumpet 3.pdf");
        assertThat(namesIn(get("/api/versions/" + versionId + "/parts/zip", VIEWER).getBody())).hasSize(2);
        assertThat(namesIn(get("/api/spex/" + SPEX_ID + "/parts/zip?instrumentIds=" + TRUMPET, VIEWER).getBody())).hasSize(2);
        run(VIEWER, "query($id: ID!) { arrangement(id: $id) { partsVersion(usedIn: \"" + SPEX_ID + "\") { files(parts: {instrumentIds: [\"" + TRUMPET + "\"]}) { id } } } }", arrangementId)
                .path("arrangement.partsVersion.files[*].id").entityList(String.class).containsExactly(first, third);
        graphQl(EDITOR).document("{ instruments { id partCount } }").execute()
                .path("instruments[?(@.id == '" + TRUMPET + "')].partCount").entityList(Integer.class).containsExactly(2);
        graphQlWithToken(serviceToken("fgv-spexify-service"))
                .document("query($id: [ID!]!) { spexifySheetMusic(numberIds: $id) { versions { files { id } } } }")
                .variable("id", List.of(numberId)).execute()
                .path("spexifySheetMusic[0].versions[0].files[*].id").entityList(String.class).containsExactly(first, third);
        assertThat(http().get().uri("/api/files/" + second).header(HttpHeaders.AUTHORIZATION, serviceToken("fgv-spexify-service"))
                .retrieve().onStatus(_ -> true, (_, _) -> {
                }).toBodilessEntity().getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // Nor is it changed, replaced, reordered or trashed again
        expectError(run(EDITOR, "mutation($id: ID!) { fileUpdate(id: $id, input: {title: \"Ny\", roleId: \"" + FileRole.OTHER + "\"}) { id } }", second), "NOT_FOUND");
        expectError(run(EDITOR, "mutation($id: ID!) { fileTrash(id: $id) { id } }", second), "NOT_FOUND");
        expectError(graphQl(EDITOR).document("mutation($version: ID!, $ids: [ID!]!) { filesReorder(versionId: $version, ids: $ids) { id } }")
                .variable("version", versionId).variable("ids", List.of(second)).execute(), "BAD_REQUEST");

        run(EDITOR, "mutation($id: ID!) { fileRestore(id: $id) { id canOpen } }", second)
                .path("fileRestore.canOpen").entity(Boolean.class).isEqualTo(true);
        assertThat(filesOf(VIEWER)).containsExactly(first, second, third);
        assertThat(get("/api/files/" + second, VIEWER).getStatusCode()).isEqualTo(HttpStatus.OK);
        graphQl(EDITOR).document("{ auditLog(filter: {entityType: \"FILE\"}) { entries { action summary } } }").execute()
                .path("auditLog.entries[0].action").entity(String.class).isEqualTo("RESTORE")
                .path("auditLog.entries[0].summary").entity(String.class).isEqualTo("Restored the file Trumpet 2")
                .path("auditLog.entries[1].action").entity(String.class).isEqualTo("TRASH")
                .path("auditLog.entries[1].summary").entity(String.class).isEqualTo("Moved the file Trumpet 2 to the trash");
    }

    @Test
    void searchLeavesOutTheTextOfATrashedFile() {
        final String query = "{ search(q: \"Trumpet\") { textHits { file { id } } } }";

        graphQl(VIEWER).document(query).execute()
                .path("search.textHits[*].file.id").entityList(String.class)
                .satisfies(ids -> assertThat(ids).containsExactlyInAnyOrder(first, second, third));
        trash(second);
        graphQl(EDITOR).document(query).execute()
                .path("search.textHits[*].file.id").entityList(String.class)
                .satisfies(ids -> assertThat(ids).containsExactlyInAnyOrder(first, third));
    }

    @Test
    void shareLinksDoNotOpenATrashedFile() {
        final String byFile = shareLink(Map.of("name", "Fil", "fileIds", List.of(second)));
        final String byVersion = shareLink(Map.of("name", "Version", "versionIds", List.of(versionId)));
        final String byInstrument = shareLink(Map.of("name", "Trumpet", "spexId", SPEX_ID, "instrumentIds", List.of(TRUMPET)));
        final String view = "query($token: String!) { sharedView(token: $token) { versions { files { id } } } }";

        assertThat(get("/api/share/" + byFile + "/files/" + second + "?download=true", null).getStatusCode()).isEqualTo(HttpStatus.OK);
        trash(second);

        for (final String token : List.of(byFile, byVersion, byInstrument)) {
            assertThat(get("/api/share/" + token + "/files/" + second, null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        }
        // Its version is not shown for it alone
        graphQl(null).document(view).variable("token", byFile).execute()
                .path("sharedView.versions").entityList(Object.class).hasSize(0);
        for (final String token : List.of(byVersion, byInstrument)) {
            graphQl(null).document(view).variable("token", token).execute()
                    .path("sharedView.versions[0].files[*].id").entityList(String.class).containsExactly(first, third);
        }
        graphQl(EDITOR).document("{ shareLinks { name files { id } downloadCount } }").execute()
                .path("shareLinks[?(@.name == 'Fil')].files[*]").entityList(Object.class).hasSize(0)
                .path("shareLinks[?(@.name == 'Fil')].downloadCount").entityList(Integer.class).containsExactly(0);
        expectError(graphQl(EDITOR).document("mutation($id: ID!) { shareLinkCreate(input: {name: \"Ny\", fileIds: [$id]}) { token } }")
                .variable("id", second).execute(), "BAD_REQUEST");

        // Restored, it is shared again, with its downloads
        run(EDITOR, "mutation($id: ID!) { fileRestore(id: $id) { id } }", second);
        assertThat(get("/api/share/" + byFile + "/files/" + second, null).getStatusCode()).isEqualTo(HttpStatus.OK);
        graphQl(EDITOR).document("{ shareLinks { name downloadCount } }").execute()
                .path("shareLinks[?(@.name == 'Fil')].downloadCount").entityList(Integer.class).containsExactly(1);
    }

    @Test
    void anAccessRequestLeavesOutATrashedFile() {
        final String ask = "mutation($files: [ID!]!) { accessRequestCreate(input: {fileIds: $files, reason: \"Vi sätter upp spexet\"}) }";

        graphQl(VIEWER).document(ask).variable("files", List.of(first, second)).execute().errors().verify();
        trash(second);
        graphQl(EDITOR).document("{ accessRequests { files { id } } }").execute()
                .path("accessRequests[0].files[*].id").entityList(String.class).containsExactly(first);
        expectError(graphQl(VIEWER).document(ask).variable("files", List.of(second)).execute(), "BAD_REQUEST");
    }

    @Test
    void onlyAnAdminDeletesAFileForGoodAndOnlyFromTheTrash() throws IOException {
        final String delete = "mutation($id: ID!) { fileDelete(id: $id) }";

        expectError(run(VIEWER, "mutation($id: ID!) { fileTrash(id: $id) { id } }", second), "FORBIDDEN");
        expectError(run(ADMIN, delete, second), "BAD_REQUEST");
        trash(second);
        expectError(run(VIEWER, "mutation($id: ID!) { fileRestore(id: $id) { id } }", second), "FORBIDDEN");
        expectError(run(EDITOR, delete, second), "FORBIDDEN");
        assertThat(stored(second)).hasSize(2);

        run(ADMIN, delete, second).errors().verify();
        assertThat(stored(second)).isEmpty();
        assertThat(filesOf(EDITOR)).containsExactly(first, third);
        expectError(run(EDITOR, "mutation($id: ID!) { fileRestore(id: $id) { id } }", second), "NOT_FOUND");
    }

    @Test
    void theTrashListsAFileOnItsOwnUnlessItsVersionIsThere() {
        final String query = "{ trash { versions { id } files { file { id title canOpen } version { id arrangement { id } } } } }";

        trash(second);
        graphQl(EDITOR).document(query).execute()
                .path("trash.files[*].file.id").entityList(String.class).containsExactly(second)
                .path("trash.files[0].file.canOpen").entity(Boolean.class).isEqualTo(false)
                .path("trash.files[0].version.id").entity(String.class).isEqualTo(versionId)
                .path("trash.files[0].version.arrangement.id").entity(String.class).isEqualTo(arrangementId);
        expectError(graphQl(VIEWER).document(query).execute(), "FORBIDDEN");

        run(EDITOR, "mutation($id: ID!) { versionTrash(id: $id) { id } }", versionId);
        graphQl(EDITOR).document(query).execute()
                .path("trash.versions[*].id").entityList(String.class).containsExactly(versionId)
                .path("trash.files").entityList(Object.class).hasSize(0);
        // The version comes back without the file, which is still in the trash
        run(EDITOR, "mutation($id: ID!) { versionRestore(id: $id) { id } }", versionId);
        assertThat(filesOf(EDITOR)).containsExactly(first, third);
        graphQl(EDITOR).document(query).execute()
                .path("trash.files[*].file.id").entityList(String.class).containsExactly(second);
    }

    @Test
    void emptyingTheTrashDeletesFilesOnTheirOwnAndThoseOfTrashedVersions() throws IOException {
        final String copy = run(EDITOR, "mutation($id: ID!) { versionCopy(id: $id) { id } }", versionId)
                .path("versionCopy.id").entity(String.class).get();
        final String original = versionId;

        versionId = copy;

        final String kept = addPart("Trumpet 4");
        final String alone = addPart("Trumpet 5");

        versionId = original;
        trash(alone);
        trash(second);
        run(EDITOR, "mutation($id: ID!) { versionTrash(id: $id) { id } }", versionId);
        expectError(graphQl(EDITOR).document("mutation { trashEmpty }").execute(), "FORBIDDEN");
        graphQl(ADMIN).document("mutation { trashEmpty }").execute().errors().verify();

        assertThat(jdbcClient.sql("SELECT uuid FROM archive_file").query(String.class).list()).containsExactly(kept);
        for (final String gone : List.of(first, second, third, alone)) {
            assertThat(stored(gone)).isEmpty();
        }
        assertThat(stored(kept)).isNotEmpty();
    }
}
