package com.ss.corp.map.trans.v2.handler;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

/** Finding a handler by the job's handler_key. */
class JobHandlerRegistryTest {

    private final JobHandler leHandler = new LegalEntityParentChildHandler(null);
    private final JobHandlerRegistry registry = new JobHandlerRegistry(List.of(leHandler));

    @Test
    void findsTheHandlerByItsKeyIgnoringSpaces() {
        assertThat(registry.find(" le_parent_child ")).containsSame(leHandler);
    }

    @Test
    void blankOrUnknownKeyFindsNothing() {
        assertThat(registry.find(null)).isEmpty();
        assertThat(registry.find("  ")).isEmpty();
        assertThat(registry.find("no_such_handler")).isEmpty();
    }
}
