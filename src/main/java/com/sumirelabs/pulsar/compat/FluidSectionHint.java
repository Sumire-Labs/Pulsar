/* SPDX-License-Identifier: LGPL-3.0-only */
package com.sumirelabs.pulsar.compat;

/** Conservative occupancy of a vanilla Fluidlogged container, one bit per {@code section & 15}. */
public interface FluidSectionHint {

    int pulsar$fluidSections();

}
