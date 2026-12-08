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

import nu.fgv.archive.server.file.ArchiveFile;
import nu.fgv.archive.server.file.ArchiveFileRepository;
import nu.fgv.archive.server.file.FilePageRepository;
import nu.fgv.archive.server.file.FileStorage;
import nu.fgv.archive.server.file.FileTypes;
import nu.fgv.archive.server.file.ProcessingStatus;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Taking files off the queue: an attempt is counted on the file being read, not on the whole batch, so that a worker
 * that dies on one file (it exits on running out of memory) does not use up the attempts of the files after it.
 */
class FileProcessorTest {

    private static ArchiveFile file(final long id) {
        final ArchiveFile file = new ArchiveFile();

        file.setId(id);
        file.setContentType(FileTypes.PDF);
        file.setChecksum("c" + id);
        file.setProcessingStatus(ProcessingStatus.PENDING);
        return file;
    }

    @Test
    void onlyTheFileBeingReadHasUsedAnAttempt() throws Exception {
        final ArchiveFileRepository repository = mock(ArchiveFileRepository.class);
        final ContentReader reader = mock(ContentReader.class);
        final FileStorage storage = mock(FileStorage.class);
        final ArchiveFile first = file(1);
        final ArchiveFile second = file(2);
        final List<String> seen = new ArrayList<>();

        when(storage.file(any(ArchiveFile.class))).thenReturn(Path.of("f"));
        when(storage.preview(any(ArchiveFile.class))).thenReturn(Path.of("p"));
        when(repository.findByProcessingStatusAndProcessingAttemptsLessThanOrderByIdAsc(eq(ProcessingStatus.PENDING), anyInt(), any(Pageable.class)))
                .thenReturn(List.of(first, second))
                .thenReturn(List.of());
        when(repository.findById(1L)).thenReturn(Optional.of(first));
        when(repository.findById(2L)).thenReturn(Optional.of(second));
        when(reader.pdf(any(), any())).thenAnswer(call -> {
            seen.add("while reading: first=" + first.getProcessingAttempts() + " second=" + second.getProcessingAttempts());
            return new ContentReader.PdfContent(1, List.of("text"), true);
        });

        final FileProcessor processor = new FileProcessor(repository, mock(FilePageRepository.class), storage, reader,
                new TransactionTemplate(mock(PlatformTransactionManager.class)));

        assertThat(processor.processPending()).isEqualTo(2);
        // The second file had not been tried yet, so it had not used an attempt, while the first was read
        assertThat(seen).containsExactly("while reading: first=1 second=0", "while reading: first=1 second=1");
        assertThat(first.getProcessingStatus()).isEqualTo(ProcessingStatus.DONE);
        assertThat(second.getProcessingStatus()).isEqualTo(ProcessingStatus.DONE);
    }
}
