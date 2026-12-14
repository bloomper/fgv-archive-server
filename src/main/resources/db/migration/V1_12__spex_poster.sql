-- The spex list shows the posters: the copy keeps the address of the poster's thumbnail from Spexipedia's change feed
-- (a revival without a poster of its own has its original's). Nothing is live, so no data is carried over.

ALTER TABLE spex
    ADD COLUMN poster_url VARCHAR(1000) NULL AFTER category_name;
