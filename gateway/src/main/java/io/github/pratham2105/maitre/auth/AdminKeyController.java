package io.github.pratham2105.maitre.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/admin/keys")
public class AdminKeyController {

    public record CreateKeyRequest(@NotBlank @Size(max = 100) String name) {
    }

    /** What the admin sees about a key. Deliberately has no hash. */
    public record KeyView(Long id, String name, String prefix, Instant createdAt, Instant revokedAt, boolean active) {
        static KeyView of(ApiKey key) {
            return new KeyView(key.getId(), key.getName(), key.getKeyPrefix(),
                    key.getCreatedAt(), key.getRevokedAt(), key.isActive());
        }
    }

    private final ApiKeyService apiKeyService;

    public AdminKeyController(ApiKeyService apiKeyService) {
        this.apiKeyService = apiKeyService;
    }

    /** The full key appears in this response only; it cannot be retrieved again. */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiKeyService.CreatedKey create(@Valid @RequestBody CreateKeyRequest request) {
        return apiKeyService.create(request.name().trim());
    }

    @GetMapping
    public List<KeyView> list() {
        return apiKeyService.listAll().stream().map(KeyView::of).toList();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> revoke(@PathVariable long id) {
        return apiKeyService.revoke(id) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }
}