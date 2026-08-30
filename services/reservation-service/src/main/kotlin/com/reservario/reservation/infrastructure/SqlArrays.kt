package com.reservario.reservation.infrastructure

import java.util.UUID

/**
 * Renders a collection of ids as a PostgreSQL array literal.
 *
 * The driver cannot infer the element type of an *empty* Java array, so `= ANY(?)` fails
 * exactly when the filter is unused — the common case. A literal with an explicit cast in
 * the SQL works for both empty and populated collections.
 */
object SqlArrays {
    fun uuids(values: Collection<UUID>): String = values.joinToString(prefix = "{", postfix = "}") { it.toString() }
}
