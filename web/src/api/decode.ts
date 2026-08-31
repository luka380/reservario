import { fromJson, type DescMessage, type MessageShape } from '@bufbuild/protobuf'
import type { JsonValue } from '@bufbuild/protobuf'

/**
 * Turns a gateway response into the type the contract promises.
 *
 * Not a cast. Protobuf's JSON mapping sends an `int64` as a *string*, so a bill total
 * arrives as `"486000"` while the generated type says `bigint`. Casting would leave the
 * client doing arithmetic on a string and finding out at the till. Decoding through the
 * schema converts it, and rejects a response that does not match the shape at all.
 *
 * Unknown fields are ignored on purpose: the server may add one before this client knows
 * about it, and an older tab should keep working rather than start throwing.
 */
export function decode<Desc extends DescMessage>(schema: Desc, json: unknown): MessageShape<Desc> {
  return fromJson(schema, (json ?? {}) as JsonValue, { ignoreUnknownFields: true })
}

/** The same, for a response the caller expects to be absent (a 204). */
export function decodeOrNull<Desc extends DescMessage>(
  schema: Desc,
  json: unknown,
): MessageShape<Desc> | null {
  return json == null || json === '' ? null : decode(schema, json)
}
