package com.github.exchange.util;

import com.github.exchange.util.ItemSerializer.ItemIdentityPolicy;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ItemIdentityPolicyTest {

    private static final String VALID_BASE64 = "aXRlbToge30=";

    @Test
    void rejectsMissingMaterial() {
        ItemIdentityPolicy.Decision decision = ItemIdentityPolicy.evaluate(
                null, VALID_BASE64, validHash(), "STONE", VALID_BASE64);

        assertRejected(decision, ItemIdentityPolicy.Failure.MATERIAL_MISSING);
    }

    @Test
    void rejectsAirMaterial() {
        ItemIdentityPolicy.Decision decision = ItemIdentityPolicy.evaluate(
                "AIR", VALID_BASE64, validHash(), "AIR", VALID_BASE64);

        assertRejected(decision, ItemIdentityPolicy.Failure.AIR_ITEM);
    }

    @Test
    void rejectsMissingSerialization() {
        ItemIdentityPolicy.Decision decision = ItemIdentityPolicy.evaluate(
                "STONE", null, validHash(), null, null);

        assertRejected(decision, ItemIdentityPolicy.Failure.SERIALIZED_MISSING);
    }

    @Test
    void rejectsEmptySerialization() {
        ItemIdentityPolicy.Decision decision = ItemIdentityPolicy.evaluate(
                "STONE", "   ", validHash(), "STONE", "   ");

        assertRejected(decision, ItemIdentityPolicy.Failure.SERIALIZED_EMPTY);
    }

    @Test
    void rejectsCorruptBase64() {
        ItemIdentityPolicy.Decision decision = ItemIdentityPolicy.evaluate(
                "STONE", "not-base64!", validHash(), null, null);

        assertRejected(
                decision, ItemIdentityPolicy.Failure.SERIALIZED_INVALID_BASE64);
    }

    @Test
    void rejectsEmptyHash() {
        ItemIdentityPolicy.Decision decision = ItemIdentityPolicy.evaluate(
                "STONE", VALID_BASE64, "", "STONE", VALID_BASE64);

        assertRejected(decision, ItemIdentityPolicy.Failure.HASH_MISSING);
    }

    @Test
    void rejectsMissingHash() {
        ItemIdentityPolicy.Decision decision = ItemIdentityPolicy.evaluate(
                "STONE", VALID_BASE64, null, "STONE", VALID_BASE64);

        assertRejected(decision, ItemIdentityPolicy.Failure.HASH_MISSING);
    }

    @Test
    void rejectsMissingRestoredItem() {
        ItemIdentityPolicy.Decision decision = ItemIdentityPolicy.evaluate(
                "STONE", VALID_BASE64, validHash(), null, null);

        assertRejected(decision, ItemIdentityPolicy.Failure.RESTORED_ITEM_MISSING);
    }

    @Test
    void rejectsRestoredAir() {
        ItemIdentityPolicy.Decision decision = ItemIdentityPolicy.evaluate(
                "STONE", VALID_BASE64, validHash(), "AIR", VALID_BASE64);

        assertRejected(decision, ItemIdentityPolicy.Failure.RESTORED_AIR);
    }

    @Test
    void acceptsEquivalentRoundTripWithDifferentYamlBytes() {
        ItemIdentityPolicy.Decision decision = ItemIdentityPolicy.evaluate(
                "STONE", VALID_BASE64, validHash(), "STONE", "aXRlbTp7fQ==");

        assertTrue(decision.isValid());
    }

    @Test
    void acceptsExistingV2IdentityFormat() {
        ItemIdentityPolicy.Decision decision = ItemIdentityPolicy.evaluate(
                "STONE", VALID_BASE64, validHash(), "STONE", VALID_BASE64);

        assertTrue(decision.isValid());
        assertEquals(ItemIdentityPolicy.Failure.NONE, decision.getFailure());
    }

    private static void assertRejected(
            ItemIdentityPolicy.Decision decision,
            ItemIdentityPolicy.Failure expectedFailure) {
        assertFalse(decision.isValid());
        assertEquals(expectedFailure, decision.getFailure());
        assertFalse(decision.getMessage().isEmpty());
    }

    private static String validHash() {
        StringBuilder hash = new StringBuilder("v2:");
        for (int index = 0; index < 64; index++) {
            hash.append('a');
        }
        return hash.toString();
    }
}
