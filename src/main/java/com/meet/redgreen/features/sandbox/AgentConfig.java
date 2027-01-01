package com.meet.redgreen.features.sandbox;

import java.util.Map;
import java.util.List;

public record AgentConfig(String runtimeImage, String sourceRoot, String testRoot, Map<String, Service> services,
                          Map<String, String> env, Map<String, List<String>> commands,
                          Map<String, Object> permissions, String instructions) {
    public record Service(String image, Map<String, String> env) {
        @Override public String toString() { return "Service[" + image + "]"; }
    }

    @Override public String toString() { return "AgentConfig[redacted]"; }
}
