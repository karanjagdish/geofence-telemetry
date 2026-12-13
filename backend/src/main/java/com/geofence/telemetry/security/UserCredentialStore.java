package com.geofence.telemetry.security;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
public class UserCredentialStore {

    private static final Logger log = LoggerFactory.getLogger(UserCredentialStore.class);

    private final Map<String, StoredUser> usersByUsername;
    private final PasswordEncoder passwordEncoder;
    private final String dummyHash;

    public UserCredentialStore(
            SecurityProperties properties,
            ObjectMapper objectMapper,
            ResourceLoader resourceLoader) {
        this.passwordEncoder = new BCryptPasswordEncoder(10);
        this.dummyHash = passwordEncoder.encode("timing-mitigation-placeholder");
        this.usersByUsername = loadUsers(properties.usersFile(), objectMapper, resourceLoader);
        log.info("Loaded {} user accounts from configured users file", usersByUsername.size());
    }

    public Optional<AuthenticatedUser> authenticate(String username, String rawPassword) {
        if (username == null
                || username.isBlank()
                || rawPassword == null
                || rawPassword.isEmpty()) {
            passwordEncoder.matches("invalid", dummyHash);
            return Optional.empty();
        }
        StoredUser stored = usersByUsername.get(username);
        if (stored == null) {
            passwordEncoder.matches(rawPassword, dummyHash);
            return Optional.empty();
        }
        if (!passwordEncoder.matches(rawPassword, stored.passwordHash())) {
            return Optional.empty();
        }
        return Optional.of(new AuthenticatedUser(stored.username(), stored.role()));
    }

    private Map<String, StoredUser> loadUsers(
            String usersFile, ObjectMapper objectMapper, ResourceLoader resourceLoader) {
        if (usersFile == null || usersFile.isBlank()) {
            throw new IllegalStateException("APP_USERS_FILE (app.security.users-file) must be set");
        }
        try (InputStream input = openUsersStream(usersFile, resourceLoader)) {
            List<SeedUserEntry> entries =
                    objectMapper.readValue(input, new TypeReference<List<SeedUserEntry>>() {});
            if (entries == null || entries.isEmpty()) {
                throw new IllegalStateException("Configured users file contains no users");
            }
            Map<String, StoredUser> loaded = new HashMap<>();
            for (SeedUserEntry entry : entries) {
                if (entry.username() == null || entry.username().isBlank()) {
                    throw new IllegalStateException(
                            "Users file contains entry with blank username");
                }
                if (entry.password() == null || entry.password().isEmpty()) {
                    throw new IllegalStateException(
                            "Users file contains entry with empty password for user: "
                                    + entry.username());
                }
                if (entry.role() == null) {
                    throw new IllegalStateException(
                            "Users file contains entry with missing role for user: "
                                    + entry.username());
                }
                if (loaded.containsKey(entry.username())) {
                    throw new IllegalStateException(
                            "Duplicate username in users file: " + entry.username());
                }
                String encoded = passwordEncoder.encode(entry.password());
                loaded.put(
                        entry.username(), new StoredUser(entry.username(), entry.role(), encoded));
            }
            return Map.copyOf(loaded);
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "Failed to load users file from configured path: " + usersFile, ex);
        }
    }

    private static InputStream openUsersStream(String location, ResourceLoader resourceLoader)
            throws IOException {
        if (location.startsWith("classpath:") || location.startsWith("file:")) {
            Resource resource = resourceLoader.getResource(location);
            if (!resource.exists()) {
                throw new IllegalStateException("Users file resource does not exist: " + location);
            }
            return resource.getInputStream();
        }
        Path path = Path.of(location);
        if (!Files.isRegularFile(path)) {
            throw new IllegalStateException("Users file does not exist: " + path.toAbsolutePath());
        }
        return Files.newInputStream(path);
    }

    private record SeedUserEntry(String username, Role role, String password) {}

    private record StoredUser(String username, Role role, String passwordHash) {}
}
