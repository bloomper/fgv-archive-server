-- A single file goes to the trash, like a version: it is hidden everywhere until it is restored, or deleted by an admin
ALTER TABLE archive_file
    ADD COLUMN trashed_at DATETIME(6) NULL,
    ADD INDEX idx_archive_file_trashed (trashed_at);
