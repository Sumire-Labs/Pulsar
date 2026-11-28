/* SPDX-License-Identifier: LGPL-3.0-only */
package com.sumirelabs.pulsar.dynamic;

/** Client render lookups can bypass all dynamic sources until this world receives its first field. */
public interface DynamicLightWorld {

    boolean pulsar$hasReceivedDynamicLight();
    void pulsar$markDynamicLightReceived();

}
