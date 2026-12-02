package cz.fit.cvut.seatlock.service;

import cz.fit.cvut.seatlock.dto.AssistantStatus;
import org.springframework.ai.chat.model.ToolContext;

/** Server-owned outcome of tool calls in one request; never supplied or chosen by the model. */
final class AssistantRequestOutcome {

    static final String CONTEXT_KEY = "seatlock.outcome";

    private AssistantStatus status = AssistantStatus.OK;

    static AssistantRequestOutcome from(ToolContext context) {
        return (AssistantRequestOutcome) context.getContext().get(CONTEXT_KEY);
    }

    synchronized void requireAuthentication() {
        if (status != AssistantStatus.ERROR) {
            status = AssistantStatus.AUTH_REQUIRED;
        }
    }

    synchronized void fail() {
        status = AssistantStatus.ERROR;
    }

    synchronized AssistantStatus status() {
        return status;
    }
}
