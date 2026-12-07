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

import nu.fgv.archive.server.document.DocumentKind;
import nu.fgv.archive.server.file.ArchiveFile;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Which versions publishing many at once takes: those with files, and a book's even without.
 */
class MaterialVersionTest {

    private static MaterialVersion documentVersion(final boolean book, final boolean withFile) {
        final DocumentKind kind = new DocumentKind();
        final Manuscript manuscript = new Manuscript();
        final MaterialVersion version = new MaterialVersion();

        kind.setBook(book);
        manuscript.setKind(kind);
        version.setKind(MaterialKind.MANUSCRIPT);
        version.setManuscript(manuscript);
        if (withFile) {
            version.getFiles().add(new ArchiveFile());
        }
        return version;
    }

    private static MaterialVersion arrangementVersion(final boolean withFile) {
        final MaterialVersion version = new MaterialVersion();

        version.setKind(MaterialKind.ARRANGEMENT);
        version.setArrangement(new Arrangement());
        if (withFile) {
            version.getFiles().add(new ArchiveFile());
        }
        return version;
    }

    @Test
    void aVersionWithFilesIsBulkPublishable() {
        assertThat(documentVersion(false, true).isBulkPublishable()).isTrue();
        assertThat(documentVersion(true, true).isBulkPublishable()).isTrue();
        assertThat(arrangementVersion(true).isBulkPublishable()).isTrue();
    }

    @Test
    void withoutFilesOnlyABooksVersionIsBulkPublishable() {
        assertThat(documentVersion(true, false).isBulkPublishable()).isTrue();
        assertThat(documentVersion(false, false).isBulkPublishable()).isFalse();
        assertThat(arrangementVersion(false).isBulkPublishable()).isFalse();
    }
}
