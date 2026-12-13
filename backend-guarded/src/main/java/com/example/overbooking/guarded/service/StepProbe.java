package com.example.overbooking.guarded.service;

import java.util.Map;

/**
 * Observation points that line up one-to-one with the steps of spec/OverbookingSafe.tla.
 *
 * <p>Lane steps are reported while the lane lock is held, so their order is the real order. Production wires no
 * probe; the trace-validation test records them and checks the run against the spec with TLC.
 */
@FunctionalInterface
public interface StepProbe {

    StepProbe NONE = (step, fields) -> {};

    void record(String step, Map<String, Object> fields);
}
