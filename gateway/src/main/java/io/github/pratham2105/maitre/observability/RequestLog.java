package io.github.pratham2105.maitre.observability;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "request_log")
public class RequestLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private long apiKeyId;
    private Instant createdAt;
    private boolean streaming;
    private String outcome;
    private int status;
    private Integer maxTokens;
    private Integer promptTokens;
    private Integer outputTokens;
    private int queueWaitMs;
    private Integer ttftMs;
    private Double itlMs;
    private int e2eMs;

    protected RequestLog() {
        // for JPA
    }

    static RequestLog from(RequestTrace trace) {
        RequestLog row = new RequestLog();
        row.apiKeyId = trace.apiKeyId();
        row.createdAt = trace.arrivedAt();
        row.streaming = trace.streaming();
        row.outcome = trace.outcome().name().toLowerCase();
        row.status = trace.status();
        row.maxTokens = trace.maxTokens();
        row.promptTokens = trace.promptTokens();
        row.outputTokens = trace.outputTokens();
        row.queueWaitMs = trace.queueWaitMs();
        row.ttftMs = trace.ttftMs();
        row.itlMs = trace.itlMs();
        row.e2eMs = trace.e2eMs();
        return row;
    }
}