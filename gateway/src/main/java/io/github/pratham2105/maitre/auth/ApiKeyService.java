package io.github.pratham2105.maitre.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ApiKeyService {

    private static final String KEY_PREFIX = "mt_";
    private static final int RANDOM_BYTES = 32;
    private static final int VISIBLE_PREFIX_LENGTH = KEY_PREFIX.length() + 8;

    private final SecureRandom random = new SecureRandom();
    private final ApiKeyRepository repository;

    public ApiKeyService(ApiKeyRepository repository) {
        this.repository = repository;
    }

    /** The only time the full key exists outside the client: returned once at creation. */
    public record CreatedKey(Long id, String name, String prefix, String key) {
    }

    @Transactional
    public CreatedKey create(String name) {
        String key = newKey();
        ApiKey saved = repository.save(new ApiKey(name, key.substring(0, VISIBLE_PREFIX_LENGTH), hash(key)));
        return new CreatedKey(saved.getId(), saved.getName(), saved.getKeyPrefix(), key);
    }

    @Transactional(readOnly = true)
    public Optional<ApiKey> authenticate(String presentedKey) {
        if (presentedKey == null || !presentedKey.startsWith(KEY_PREFIX)) {
            return Optional.empty();
        }
        return repository.findByKeyHash(hash(presentedKey)).filter(ApiKey::isActive);
    }

    @Transactional
    public boolean revoke(long id) {
        Optional<ApiKey> key = repository.findById(id);
        key.ifPresent(k -> {
            k.revoke();
            repository.save(k);
        });
        return key.isPresent();
    }

    @Transactional(readOnly = true)
    public List<ApiKey> listAll() {
        return repository.findAll(Sort.by("id"));
    }

    private String newKey() {
        byte[] bytes = new byte[RANDOM_BYTES];
        random.nextBytes(bytes);
        return KEY_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    // Keys are 256 random bits, so a fast hash is safe; a slow password hash (BCrypt) would add ~100 ms to every request.
    static String hash(String key) {
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha256.digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required on every Java platform", e);
        }
    }
}