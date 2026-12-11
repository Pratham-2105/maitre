package io.github.pratham2105.maitre.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ApiKeyServiceTest {

    private final ApiKeyRepository repository = mock(ApiKeyRepository.class);
    private final ApiKeyService service = new ApiKeyService(repository);

    @Test
    void createdKeyHasPrefixAndOnlyItsHashIsStored() {
        when(repository.save(any(ApiKey.class))).thenAnswer(call -> call.getArgument(0));

        ApiKeyService.CreatedKey created = service.create("locust");

        assertThat(created.key()).startsWith("mt_").hasSize(46);
        ArgumentCaptor<ApiKey> saved = ArgumentCaptor.forClass(ApiKey.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getKeyPrefix()).isEqualTo(created.key().substring(0, 11));
    }

    @Test
    void hashIsSha256Hex() {
        assertThat(ApiKeyService.hash("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void unknownKeyIsRejected() {
        when(repository.findByKeyHash(anyString())).thenReturn(Optional.empty());

        assertThat(service.authenticate("mt_unknown")).isEmpty();
    }

    @Test
    void revokedKeyIsRejected() {
        ApiKey key = new ApiKey("old", "mt_12345678", "irrelevant");
        key.revoke();
        when(repository.findByKeyHash(anyString())).thenReturn(Optional.of(key));

        assertThat(service.authenticate("mt_whatever")).isEmpty();
    }

    @Test
    void keyWithoutPrefixNeverReachesTheDatabase() {
        assertThat(service.authenticate("sk-openai-key")).isEmpty();
        verifyNoInteractions(repository);
    }
}