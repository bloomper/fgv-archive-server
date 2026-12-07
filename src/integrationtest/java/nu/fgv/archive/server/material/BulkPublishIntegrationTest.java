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

package nu.fgv.archive.server.material;

import nu.fgv.archive.server.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Publishing many versions at once, after a migration: as publishing each one does.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
class BulkPublishIntegrationTest extends AbstractIntegrationTest {

    private static final String UNPUBLISHED = "{ unpublishedVersions { id kind } }";

    private String manuscriptVersion() {
        return graphQl(EDITOR).document("mutation($spex: ID!) { manuscriptCreate(input: {spexId: $spex}) { versions { id } } }")
                .variable("spex", SPEX_ID).execute()
                .path("manuscriptCreate.versions[0].id").entity(String.class).get();
    }

    private String arrangementVersion(final String title) {
        return graphQl(EDITOR).document("mutation($number: ID!) { arrangementCreate(input: {numberId: $number}) { versions { id } } }")
                .variable("number", number(SPEX_ID, title)).execute()
                .path("arrangementCreate.versions[0].id").entity(String.class).get();
    }

    private int publish(final String user, final List<String> ids, final String kind) {
        return graphQl(user).document("mutation($ids: [ID!], $kind: MaterialKind) { versionsPublish(ids: $ids, kind: $kind) }")
                .variable("ids", ids).variable("kind", kind).execute()
                .path("versionsPublish").entity(Integer.class).get();
    }

    private int audited(final String action) {
        return jdbcClient.sql("SELECT COUNT(*) FROM audit_entry WHERE action = ? AND entity_type = 'VERSION'")
                .param(action).query(Integer.class).single();
    }

    private void assertVisibleToUsers(final String versionId, final boolean visible) {
        final var path = graphQl(VIEWER).document("query($id: ID!) { version(id: $id) { published } }").variable("id", versionId).execute()
                .path("version");

        if (visible) {
            path.hasValue();
        } else {
            path.valueIsNull();
        }
    }

    @Test
    void editorsPublishTheVersionsGivenOrEveryUnpublishedOneOutsideTheTrash() {
        final String first = manuscriptVersion();
        final String second = manuscriptVersion();
        final String overture = arrangementVersion("Ouvertyr");
        final String finale = arrangementVersion("Final");
        final String trashed = manuscriptVersion();
        final String inTrashedParent = arrangementVersion("Entréakt");

        graphQl(EDITOR).document("mutation($id: ID!) { versionTrash(id: $id) { id } }").variable("id", trashed).execute()
                .path("versionTrash.id").hasValue();
        final String trashedParent = graphQl(EDITOR).document("query($id: ID!) { version(id: $id) { parentId } }")
                .variable("id", inTrashedParent).execute().path("version.parentId").entity(String.class).get();
        graphQl(EDITOR).document("mutation($id: ID!) { arrangementTrash(id: $id) { id } }").variable("id", trashedParent).execute()
                .path("arrangementTrash.id").hasValue();

        expectError(graphQl(VIEWER).document("mutation { versionsPublish }").execute(), "FORBIDDEN");
        expectError(graphQl(VIEWER).document(UNPUBLISHED).execute(), "FORBIDDEN");
        graphQl(EDITOR).document(UNPUBLISHED).execute()
                .path("unpublishedVersions[*].id").entityList(String.class).containsExactly(first, second, overture, finale);

        // The ones given: one already published and one in the trash are left as they are
        assertThat(publish(EDITOR, List.of(first, first, trashed), null)).isEqualTo(1);
        assertThat(publish(EDITOR, List.of(first), null)).isZero();
        // Every unpublished one of a kind, then every one left
        assertThat(publish(EDITOR, null, "ARRANGEMENT")).isEqualTo(2);
        graphQl(EDITOR).document(UNPUBLISHED).execute().path("unpublishedVersions[*].id").entityList(String.class).containsExactly(second);
        assertThat(publish(ADMIN, null, null)).isEqualTo(1);
        assertThat(publish(EDITOR, null, null)).isZero();
        graphQl(EDITOR).document(UNPUBLISHED).execute().path("unpublishedVersions").entityList(Object.class).hasSize(0);

        // Each is published as versionPublish publishes it: visible to users, and in the audit log
        List.of(first, second, overture, finale).forEach(id -> assertVisibleToUsers(id, true));
        assertVisibleToUsers(trashed, false);
        assertThat(audited("PUBLISH")).isEqualTo(4);
        graphQl(EDITOR).document("query($id: ID!) { version(id: $id) { published } }").variable("id", inTrashedParent).execute()
                .path("version.published").entity(Boolean.class).isEqualTo(false);
    }

    @Test
    void anUnknownVersionOrTooManyAreRefusedAndNothingIsPublished() {
        final String first = manuscriptVersion();

        expectError(graphQl(EDITOR).document("mutation($ids: [ID!]) { versionsPublish(ids: $ids) }")
                .variable("ids", List.of(first, UUID.randomUUID().toString())).execute(), "NOT_FOUND");
        expectError(graphQl(EDITOR).document("mutation($ids: [ID!]) { versionsPublish(ids: $ids) }")
                .variable("ids", Collections.nCopies(1001, first)).execute(), "BAD_REQUEST");
        assertVisibleToUsers(first, false);
        assertThat(audited("PUBLISH")).isZero();
    }
}
