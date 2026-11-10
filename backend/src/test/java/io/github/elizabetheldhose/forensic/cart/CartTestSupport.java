package io.github.elizabetheldhose.forensic.cart;

import io.github.elizabetheldhose.forensic.support.IntegrationTestSupport;

/**
 * Cart tests share the full-application context and containers in {@link IntegrationTestSupport}
 * (PostgreSQL and Redis start in a static initializer, so a missing Docker daemon FAILS the suite
 * instead of skipping it).
 */
abstract class CartTestSupport extends IntegrationTestSupport {
}
