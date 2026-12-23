package com.reservario.platform.core.sql

import java.util.UUID

/**
 * Writes a collection of ids as a PostgreSQL array literal.
 *
 * The driver cannot tell the element type of an empty Java array, so `= ANY(?)` fails exactly when a
 * filter is left out. A literal with a cast in the SQL works for both.
 */
object SqlArrays {
    fun uuids(values: Collection<UUID>): String = values.joinToString(prefix = "{", postfix = "}") { it.toString() }
}
