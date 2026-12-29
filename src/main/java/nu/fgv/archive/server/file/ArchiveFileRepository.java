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

import nu.fgv.archive.server.material.MaterialVersion;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Repository for {@link ArchiveFile}.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
public interface ArchiveFileRepository extends JpaRepository<ArchiveFile, Long> {

    /**
     * A file in or out of the trash, for restoring and deleting it. Everything else takes
     * {@link #findByUuidAndTrashedAtIsNull}.
     */
    Optional<ArchiveFile> findByUuid(UUID uuid);

    Optional<ArchiveFile> findByUuidAndTrashedAtIsNull(UUID uuid);

    List<ArchiveFile> findByUuidInAndTrashedAtIsNull(Collection<UUID> uuids);

    List<ArchiveFile> findByIdInAndTrashedAtIsNull(Collection<Long> ids);

    List<ArchiveFile> findByVersionInAndTrashedAtIsNullOrderByPositionAscIdAsc(Collection<MaterialVersion> versions);

    /**
     * Every file of a version, also those in the trash.
     */
    List<ArchiveFile> findByVersion(MaterialVersion version);

    /**
     * The files in the trash on their own, the latest first.
     */
    List<ArchiveFile> findByTrashedAtIsNotNullOrderByTrashedAtDescIdDesc();

    /**
     * The files waiting for the worker that have attempts left; also those in the trash, so that a restored one is ready.
     */
    List<ArchiveFile> findByProcessingStatusAndProcessingAttemptsLessThanOrderByIdAsc(ProcessingStatus status, int attempts,
                                                                                      Pageable pageable);

    /**
     * Marks failed the waiting files that have used up their attempts, e.g. because the worker died while reading them.
     */
    @Modifying
    @Query("""
            UPDATE ArchiveFile f SET f.processingStatus = nu.fgv.archive.server.file.ProcessingStatus.FAILED,
                   f.processingError = COALESCE(f.processingError, 'Gave up after repeated attempts')
            WHERE f.processingStatus = nu.fgv.archive.server.file.ProcessingStatus.PENDING AND f.processingAttempts >= :attempts""")
    int failExhausted(int attempts);

    List<ArchiveFile> findByProcessingStatusAndHasPreviewTrue(ProcessingStatus status);

    @Query("SELECT f FROM ArchiveFile f JOIN f.instruments i WHERE i = :instrument")
    List<ArchiveFile> findByInstrument(Instrument instrument);

    @Query("SELECT COALESCE(SUM(f.size), 0) FROM ArchiveFile f")
    long totalSize();

    /**
     * Queues failed files, and PDFs and images without a page count or preview, for the worker again.
     */
    @Modifying
    @Query("""
            UPDATE ArchiveFile f SET f.processingStatus = nu.fgv.archive.server.file.ProcessingStatus.PENDING, f.processingAttempts = 0
            WHERE f.processingStatus = nu.fgv.archive.server.file.ProcessingStatus.FAILED
               OR (f.processingStatus = nu.fgv.archive.server.file.ProcessingStatus.DONE AND f.contentType = 'application/pdf'
                   AND (f.hasPreview = false OR f.pages IS NULL))""")
    int requeueIncomplete();
}
