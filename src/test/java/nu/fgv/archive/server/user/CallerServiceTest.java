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

package nu.fgv.archive.server.user;

import nu.fgv.archive.server.TestClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * How the caller is recorded.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@ExtendWith(MockitoExtension.class)
class CallerServiceTest {

    private final TestClock clock = new TestClock(Instant.parse("2026-11-01T10:00:00Z"));
    @Mock
    private AppUserRepository repository;
    @Mock
    private PlatformTransactionManager transactionManager;
    private CallerService service;

    @BeforeEach
    void setUp() {
        service = new CallerService(repository, clock, transactionManager);
        lenient().when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        lenient().when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void aRaceWithAnotherInstanceIsRetried() {
        final Caller caller = new Caller("s-1", "lisa", "Lisa", null, Set.of(Role.USER));
        final AppUser existing = new AppUser();

        existing.setId(1L);
        existing.setSubject("s-1");
        when(repository.findBySubject("s-1")).thenReturn(Optional.empty()).thenReturn(Optional.of(existing));
        when(repository.save(any())).thenThrow(new DataIntegrityViolationException("duplicate")).thenAnswer(invocation -> invocation.getArgument(0));

        assertThat(service.record(caller).getId()).isEqualTo(1L);
    }

    @Test
    void simultaneousFirstRequestsInsertTheCallerOnce() throws Exception {
        final Caller caller = new Caller("s-1", "lisa", "Lisa", null, Set.of(Role.USER));
        final AtomicReference<AppUser> stored = new AtomicReference<>();
        final CountDownLatch start = new CountDownLatch(1);

        when(repository.findBySubject("s-1")).thenAnswer(_ -> Optional.ofNullable(stored.get()));
        when(repository.save(any())).thenAnswer(invocation -> {
            final AppUser user = invocation.getArgument(0);

            Thread.sleep(20);
            if (user.getId() == null) {
                user.setId(1L);
                if (!stored.compareAndSet(null, user)) {
                    throw new DataIntegrityViolationException("duplicate");
                }
            }
            return user;
        });

        try (ExecutorService executor = Executors.newFixedThreadPool(5)) {
            final List<Future<AppUser>> results = java.util.stream.IntStream.range(0, 5)
                    .mapToObj(_ -> executor.submit(() -> {
                        start.await();
                        return service.record(caller);
                    })).toList();

            start.countDown();
            for (final Future<AppUser> result : results) {
                assertThat(result.get().getId()).isEqualTo(1L);
            }
        }
        verify(repository, times(1)).save(any());
    }
}
