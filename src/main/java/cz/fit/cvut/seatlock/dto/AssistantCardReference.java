package cz.fit.cvut.seatlock.dto;

import java.util.UUID;

/** Common server-side data for links, listing de-duplication and chat memory. */
public interface AssistantCardReference {
    UUID referenceId();
    String name();
    String date();
    String url();
}
