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

package nu.fgv.archive.server.spex;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SpexCharacterRepository extends JpaRepository<SpexCharacter, Long> {

    Optional<SpexCharacter> findByUuid(UUID uuid);

    /**
     * Characters whose name contains the text, regardless of case.
     */
    @Query("SELECT c FROM SpexCharacter c WHERE c.retired = false AND LOWER(c.name) LIKE :pattern ESCAPE '\\' ORDER BY c.name, c.id")
    List<SpexCharacter> search(String pattern);

    List<SpexCharacter> findBySpexIdInAndRetiredFalseOrderByPositionAscIdAsc(Collection<UUID> spexIds);
}
