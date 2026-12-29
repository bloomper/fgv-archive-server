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

import org.jspecify.annotations.Nullable;
import org.springframework.security.access.AccessDeniedException;

import java.util.Set;

/**
 * The caller of the current request: their Keycloak subject, username, display name, email address and roles on
 * {@code fgv-archive}, and whether they also have access to Spexify.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
public record Caller(String subject, String username, @Nullable String displayName, @Nullable String email,
                     Set<Role> roles, boolean spexifyUser) {

    public Caller {
        roles = Set.copyOf(roles);
    }

    /**
     * A caller without access to Spexify.
     */
    public Caller(final String subject, final String username, final @Nullable String displayName, final @Nullable String email,
                  final Set<Role> roles) {
        this(subject, username, displayName, email, roles, false);
    }

    public boolean isImport() {
        return roles.contains(Role.IMPORT);
    }

    public void requireImport() {
        if (!isImport()) {
            throw new org.springframework.security.access.AccessDeniedException("IMPORT required");
        }
    }

    public boolean isUser() {
        return roles.contains(Role.USER);
    }

    /**
     * Editors see unpublished versions, open restricted files and change the archive; admins can do everything editors
     * can.
     */
    public boolean isEditor() {
        return isUser() && (roles.contains(Role.EDITOR) || roles.contains(Role.ADMIN));
    }

    public boolean isAdmin() {
        return isUser() && roles.contains(Role.ADMIN);
    }

    public boolean isLinksService() {
        return roles.contains(Role.LINKS);
    }

    /**
     * Spexify's service account, which reads open, published arrangement versions and their files.
     */
    public boolean isSpexifyService() {
        return roles.contains(Role.SPEXIFY);
    }

    public boolean isNotifier() {
        return roles.contains(Role.NOTIFY);
    }

    public void requireUser() {
        if (!isUser()) {
            throw new AccessDeniedException("USER required");
        }
    }

    public void requireEditor() {
        if (!isEditor()) {
            throw new AccessDeniedException("EDITOR required");
        }
    }

    public void requireAdmin() {
        if (!isAdmin()) {
            throw new AccessDeniedException("ADMIN required");
        }
    }

    /**
     * The name to show for the caller: the display name, else the username.
     */
    public String name() {
        return displayName == null ? username : displayName;
    }
}
