/*
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.sumirelabs.pulsar.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StoreFenceTest {

    @Test
    void findsTheFenceOfThisJava() {
        StoreFence.fallback = 1;
        StoreFence.storeStore();
        assertEquals(1, StoreFence.fallback, "The slow volatile store ran instead");
    }

}
