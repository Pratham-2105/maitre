package io.github.pratham2105.maitre.proxy;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/v1/chat/completions")
public class ChatCompletionController {

    private final LlamaCppClient llamaCppClient;

    public ChatCompletionController(LlamaCppClient llamaCppClient) {
        this.llamaCppClient = llamaCppClient;
    }

    @PostMapping(
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ChatCompletionResponse createChatCompletion(@Valid @RequestBody ChatCompletionRequest request) {
        if (request.isStreaming()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Streaming (stream=true) is not supported yet; scheduled for M3"
            );
        }
        return llamaCppClient.chatCompletion(request);
    }
}